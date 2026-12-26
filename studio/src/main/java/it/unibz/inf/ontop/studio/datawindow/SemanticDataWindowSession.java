package it.unibz.inf.ontop.studio.datawindow;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.hash.Hashing;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import it.unibz.inf.ontop.rdf4j.repository.OntopRepository;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.StudioToolValidationException;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.ProvenanceMaterializerVisitor;
import it.unibz.inf.ontop.studio.source.SourceDescriptor;
import it.unibz.inf.ontop.studio.source.SourceKind;
import it.unibz.inf.ontop.studio.source.SourceManifestStore;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.Model;
import org.eclipse.rdf4j.model.Resource;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.impl.LinkedHashModel;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.model.vocabulary.RDF;
import org.eclipse.rdf4j.model.vocabulary.RDF4J;
import org.eclipse.rdf4j.model.vocabulary.SHACL;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.TupleQuery;
import org.eclipse.rdf4j.query.TupleQueryResult;
import org.eclipse.rdf4j.repository.RepositoryException;
import org.eclipse.rdf4j.repository.sail.SailRepository;
import org.eclipse.rdf4j.repository.sail.SailRepositoryConnection;
import org.eclipse.rdf4j.rio.RDFFormat;
import org.eclipse.rdf4j.sail.memory.MemoryStore;
import org.eclipse.rdf4j.sail.shacl.ShaclSail;
import org.eclipse.rdf4j.sail.shacl.ShaclSailValidationException;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * PowerBuilder-inspired 4-buffer Semantic DataWindow execution session.
 * Populates OriginalShadow, Filtered, ErrorReview (backed by W3C RDF4J ShaclSail + 3-state override conflict
 * resolution + grounded document quotes), and Primary with bounded deterministic ordering.
 */
public final class SemanticDataWindowSession {
    public static final int DEFAULT_LIMIT = 200;
    public static final int HARD_MAX_LIMIT = 1000;
    private static final int FILTERED_SAMPLE_LIMIT = 50;
    private static final SimpleValueFactory VALUES = SimpleValueFactory.getInstance();
    private static final Pattern SAFE_COLUMN = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");

    private SemanticDataWindowSession() {}

    public static ObjectNode preview(Path projectRoot,
                                     PipelineSpec spec,
                                     String selectedNodeId,
                                     OverrideStore.LoadedOverrides overrides,
                                     int requestedLimit,
                                     Path dataDir,
                                     ObjectMapper mapper) throws Exception {
        int limit = requestedLimit <= 0 ? DEFAULT_LIMIT : Math.min(requestedLimit, HARD_MAX_LIMIT);
        Path root = StudioSourceSupport.projectRoot(projectRoot);
        Map<String, SourceDescriptor> sourceById = new LinkedHashMap<>();
        for (SourceDescriptor src : SourceManifestStore.listMerged(root, mapper)) {
            sourceById.put(src.id(), src);
        }

        // Resolve base relation names for every Track A source node.
        Map<String, List<String>> baseRelByNode = new LinkedHashMap<>();
        Map<String, SourceDescriptor> sqlSourceByNode = new LinkedHashMap<>();
        for (PipelineSpec.PipelineNode node : spec.nodes) {
            if ("sql-relation".equals(node.track) && "source".equals(node.kind)) {
                String sourceId = node.config.path("sourceId").asText("").trim();
                SourceDescriptor sd = sourceById.get(sourceId);
                if (sd != null) {
                    sqlSourceByNode.put(node.id, sd);
                    String table = node.config.path("table").asText("").trim();
                    if (!table.isEmpty()) {
                        baseRelByNode.put(node.id, List.of(table));
                    } else {
                        baseRelByNode.put(node.id, List.of(PipelineSpec.sqlSafeIdentifierPart("src_" + node.id)));
                    }
                }
            }
        }

        // Compile canonical Ontop 5 JsonLenses + OBDA + SHACL shapes.
        OntopLensesCompilerVisitor.CompileResult compiled = OntopLensesCompilerVisitor.compile(
                spec, baseRelByNode, OverrideStore.toCompilerRows(overrides), mapper);

        // Determine active target node (default to Track A output node, else Track B review/output).
        PipelineSpec.PipelineNode activeNode = resolveActiveNode(spec, selectedNodeId);

        ObjectNode result = mapper.createObjectNode()
                .put("ok", true)
                .put("pipelineId", spec.id)
                .put("pipelineName", spec.name)
                .put("semanticDigest", spec.semanticDigest(mapper))
                .put("activeNodeId", activeNode == null ? "" : activeNode.id)
                .put("activeTrack", activeNode == null ? "sql-relation" : activeNode.track)
                .put("limit", limit)
                .put("overridesRevision", overrides == null ? "" : overrides.revision);
        result.set("lensesJson", compiled.lensesJson);
        result.put("lensesText", compiled.lensesText);
        result.put("obdaMapping", compiled.obdaMapping);
        result.put("shapesTurtle", compiled.shapesTurtle);
        ArrayNode warnArr = result.putArray("warnings");
        for (String w : compiled.warnings) warnArr.add(w);

        ObjectNode nodeStats = result.putObject("nodeStats");
        ArrayNode columnsArr = result.putArray("columns");
        ArrayNode qualityArr = result.putArray("columnQuality");
        ArrayNode primaryArr = result.putArray("primary");
        ArrayNode errorArr = result.putArray("errorReview");
        ArrayNode filteredArr = result.putArray("filtered");
        ArrayNode originalArr = result.putArray("originalShadow");

        Path tempDir = Files.createTempDirectory("dyontop-dw-");
        Path dbFile = tempDir.resolve("preview.duckdb");
        try {
            boolean hasSqlSources = !sqlSourceByNode.isEmpty();
            boolean ontopValidated = false;
            int ontopTripleCount = 0;
            String ontopError = "";
            String sqlError = "";
            String sqlPlan = "";
            List<String> availableColumns = new ArrayList<>();

            // Pre-populate Track A nodeStats so every sql-relation node always has deterministic stats.
            for (PipelineSpec.PipelineNode n : spec.nodes) {
                if ("sql-relation".equals(n.track)) {
                    ObjectNode stat = nodeStats.putObject(n.id);
                    stat.put("track", "sql-relation");
                    stat.put("primaryCount", 0).put("errorCount", 0).put("filteredCount", 0).put("originalCount", 0);
                }
            }

            if (hasSqlSources) {
                Class.forName("org.duckdb.DuckDBDriver");
                try (Connection conn = DriverManager.getConnection("jdbc:duckdb:" + dbFile)) {
                    configureDuckDb(conn);
                    Set<String> materializedNodeIds = materializeBaseTables(
                            conn, root, dataDir, sqlSourceByNode, baseRelByNode, warnArr, nodeStats);

                    // Validate generated Ontop Lenses + OBDA against real DuckDB via OntopRepository only when at least one base table materialized.
                    if (!materializedNodeIds.isEmpty()
                            && !compiled.obdaMapping.isBlank() && compiled.obdaMapping.contains("mappingId")) {
                        try {
                            String ontTtl = buildMinimalOntologyForCompiled(spec);
                            OntopVerification verification = verifyWithOntop(dbFile, ontTtl, compiled.obdaMapping, compiled.lensesText);
                            sqlPlan = verification.sqlPlan;
                            ontopTripleCount = verification.tripleCount;
                            ontopValidated = true;
                        } catch (Exception e) {
                            ontopError = StudioToolValidationException.sanitizeSqlMessage(
                                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                            warnArr.add("Ontop Lens verification notice: " + ontopError);
                        }
                    }

                    PipelineSpec.PipelineNode sqlFocus = (activeNode != null && "sql-relation".equals(activeNode.track))
                            ? activeNode
                            : findFirstSqlNode(spec, "ontology-output");
                    if (sqlFocus == null) {
                        sqlFocus = findFirstSqlNode(spec, "rule-transform");
                    }
                    if (sqlFocus == null) {
                        sqlFocus = findFirstSqlNode(spec, "source");
                    }
                    if (sqlFocus != null) {
                        String bufSqlErr = populateSqlBuffers(
                                conn, spec, sqlFocus, baseRelByNode, materializedNodeIds, overrides, limit,
                                root, mapper, columnsArr, qualityArr,
                                primaryArr, errorArr, filteredArr, originalArr, nodeStats,
                                activeNode != null && "sql-relation".equals(activeNode.track),
                                availableColumns, warnArr);
                        if (!bufSqlErr.isEmpty()) {
                            sqlError = bufSqlErr;
                        }
                    }
                }
            }

            result.put("ontopValidated", ontopValidated);
            result.put("ontopTripleCount", ontopTripleCount);
            result.put("sqlPlan", sqlPlan);
            if (!ontopError.isEmpty()) {
                result.put("ontopError", ontopError);
            }
            if (!sqlError.isEmpty()) {
                result.put("sqlError", sqlError);
            }
            if (!availableColumns.isEmpty()) {
                ArrayNode availArr = result.putArray("availableColumns");
                for (String c : availableColumns) {
                    availArr.add(c);
                }
            }

            // Populate Track B (rdf-facts) document extraction review candidates + PROV-O summary.
            ObjectNode review = ProvenanceMaterializerVisitor.collectCandidates(root, spec, dataDir, mapper);
            int docChoices = review.path("choices").size();
            for (PipelineSpec.PipelineNode n : spec.nodes) {
                if ("rdf-facts".equals(n.track)) {
                    ObjectNode stat = nodeStats.putObject(n.id);
                    stat.put("track", "rdf-facts");
                    if ("source".equals(n.kind)) {
                        stat.put("originalCount", review.path("evidence").size());
                    } else {
                        stat.put("errorCount", docChoices);
                    }
                }
            }
            result.set("documentReview", review);
            for (JsonNode choice : review.path("choices")) {
                String choiceId = choice.path("choiceId").asText("");
                String anchorKey = docChoiceAnchorKey(spec.id, choiceId, choice.path("sectionIri").asText(""));
                if (overrides != null && overrides.byAnchor.containsKey(anchorKey)) {
                    OverrideStore.OverrideEntry ov = overrides.byAnchor.get(anchorKey);
                    if ("REJECT_ROW".equals(ov.decision)) {
                        ObjectNode row = mapper.createObjectNode()
                                .put("rowAnchorKey", anchorKey)
                                .put("originTrack", "doc-extract")
                                .put("nodeId", "rev_doc")
                                .put("keyDisplay", choice.path("item").asText(""))
                                .put("status", "Rejected")
                                .put("reasonCode", "REJECT_ROW")
                                .put("excludedByNodeLabel", "Evidence Review Gate")
                                .put("filterCondition", "Human rejected candidate extraction");
                        row.putObject("cells").put("item", choice.path("item").asText(""));
                        filteredArr.add(row);
                        continue;
                    }
                    if ("PATCH_AND_ACCEPT".equals(ov.decision)) {
                        ObjectNode row = mapper.createObjectNode()
                                .put("rowAnchorKey", anchorKey)
                                .put("originTrack", "doc-extract")
                                .put("nodeId", "rev_doc")
                                .put("keyDisplay", choice.path("item").asText(""))
                                .put("status", "HumanModified")
                                .put("choiceId", choiceId);
                        ObjectNode cells = row.putObject("cells");
                        cells.put("item", ov.cellPatches.getOrDefault("item", choice.path("item").asText("")));
                        cells.put("alignment", choice.path("alignment").asText(""));
                        cells.put("source", choice.path("sourceFile").asText("") + " · " + choice.path("anchorLocation").asText(""));
                        if (activeNode != null && "rdf-facts".equals(activeNode.track)) {
                            primaryArr.add(row);
                        }
                        continue;
                    }
                }
                ObjectNode errRow = mapper.createObjectNode()
                        .put("rowAnchorKey", anchorKey)
                        .put("originTrack", "doc-extract")
                        .put("nodeId", "rev_doc")
                        .put("choiceId", choiceId)
                        .put("reviewId", review.path("reviewId").asText(""))
                        .put("keyDisplay", choice.path("item").asText(""))
                        .put("subjectIri", choice.path("subjectIri").asText(""))
                        .put("predicateOrClass", choice.path("predicateOrClass").asText(""))
                        .put("sourceFile", choice.path("sourceFile").asText(""))
                        .put("anchorLocation", choice.path("anchorLocation").asText(""))
                        .put("sectionIri", choice.path("sectionIri").asText(""))
                        .put("verbatimQuote", choice.path("verbatimQuote").asText(""))
                        .put("status", "PendingReview")
                        .put("reasonCode", "DOC_EXTRACTION_REVIEW")
                        .put("diagnosticMessage", choice.path("alignment").asText("Pending evidence review"));
                errRow.set("requires", choice.path("requires").deepCopy());
                ObjectNode cells = errRow.putObject("cells");
                cells.put("item", choice.path("item").asText(""));
                cells.put("alignment", choice.path("alignment").asText(""));
                errRow.putObject("originalCells").setAll(cells);
                errorArr.add(errRow);
            }

            // Include PROV-O summary of already-materialized project facts.nq.
            ObjectNode draft = StudioSourceSupport.readProjectOntologyDraft(root);
            String existingFacts = draft.path("documents").path("facts").asText("");
            result.set("provSummary", ProvenanceMaterializerVisitor.summarizeProvO(existingFacts, mapper));

            ObjectNode counts = result.putObject("counts");
            counts.put("primary", primaryArr.size());
            counts.put("errorReview", errorArr.size());
            counts.put("filtered", filteredArr.size());
            counts.put("originalShadow", originalArr.size());
            return result;
        } finally {
            deleteRecursively(tempDir);
        }
    }

    private static String populateSqlBuffers(Connection conn,
                                             PipelineSpec spec,
                                             PipelineSpec.PipelineNode focusNode,
                                             Map<String, List<String>> baseRelByNode,
                                             Set<String> materializedNodeIds,
                                             OverrideStore.LoadedOverrides overrides,
                                             int limit,
                                             Path projectRoot,
                                             ObjectMapper mapper,
                                             ArrayNode columnsArr,
                                             ArrayNode qualityArr,
                                             ArrayNode primaryArr,
                                             ArrayNode errorArr,
                                             ArrayNode filteredArr,
                                             ArrayNode originalArr,
                                             ObjectNode nodeStats,
                                             boolean emitToMainBuffers,
                                             List<String> availableColumnsOut,
                                             ArrayNode warnArr) throws Exception {
        // Resolve the effective base table + ordered filter chain + output SHACL rules for focusNode.
        PipelineSpec.PipelineNode sourceNode = findUpstreamSource(spec, focusNode);
        if (sourceNode == null || !baseRelByNode.containsKey(sourceNode.id)
                || !materializedNodeIds.contains(sourceNode.id)) {
            return "";
        }
        String tableName = OntopLensesCompilerVisitor.stripQuotes(baseRelByNode.get(sourceNode.id).get(0));
        String quotedTable = OntopLensesCompilerVisitor.quoted(tableName);

        List<PipelineSpec.PipelineNode> chain = upstreamSqlChain(spec, focusNode);
        List<String> keyCols = new ArrayList<>();
        List<String> nonNullCols = new ArrayList<>();
        String combinedFilter = "";
        PipelineSpec.PipelineNode filterNode = null;
        PipelineSpec.PipelineNode outputNode = null;
        for (PipelineSpec.PipelineNode step : chain) {
            if ("source".equals(step.kind) || "rule-transform".equals(step.kind) || "ontology-output".equals(step.kind)) {
                List<String> stepKeys = readStringArray(step.config.path("keyColumns"));
                if (!stepKeys.isEmpty()) keyCols = stepKeys;
                for (String nn : readStringArray(step.config.path("nonNullColumns"))) {
                    if (!nonNullCols.contains(nn)) nonNullCols.add(nn);
                }
            }
            if ("rule-transform".equals(step.kind)) {
                String f = step.config.path("filterExpression").asText("").trim();
                if (!f.isEmpty()) {
                    combinedFilter = combinedFilter.isEmpty() ? f : "(" + combinedFilter + ") AND (" + f + ")";
                    filterNode = step;
                }
            }
            if ("ontology-output".equals(step.kind)) {
                outputNode = step;
            }
        }
        if (outputNode == null) {
            outputNode = findDownstreamSqlOutput(spec, focusNode);
            if (outputNode != null) {
                for (String nn : readStringArray(outputNode.config.path("nonNullColumns"))) {
                    if (!nonNullCols.contains(nn)) nonNullCols.add(nn);
                }
            }
        }

        // Discover columns & DuckDB types.
        List<String> columns = new ArrayList<>();
        Map<String, String> colTypes = new LinkedHashMap<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("DESCRIBE SELECT * FROM " + quotedTable)) {
            while (rs.next()) {
                String col = rs.getString("column_name");
                String type = rs.getString("column_type");
                columns.add(col);
                colTypes.put(col, type == null ? "VARCHAR" : type);
            }
        } catch (SQLException e) {
            String msg = StudioToolValidationException.sanitizeSqlMessage(e.getMessage());
            warnArr.add("SQL table inspection notice on node '" + focusNode.id + "': " + msg);
            nodeStats.withObjectProperty(focusNode.id).put("skipped", true).put("warning", msg);
            return msg;
        }
        availableColumnsOut.clear();
        availableColumnsOut.addAll(columns);
        List<String> effectiveKeys = new ArrayList<>();
        for (String k : keyCols) {
            if (columns.contains(k)) effectiveKeys.add(k);
        }
        if (effectiveKeys.isEmpty() && !columns.isEmpty()) {
            effectiveKeys.add(columns.get(0));
        }

        StringBuilder orderSql = new StringBuilder();
        if (!effectiveKeys.isEmpty()) {
            orderSql.append(" ORDER BY ");
            for (int i = 0; i < effectiveKeys.size(); i++) {
                if (i > 0) orderSql.append(", ");
                orderSql.append(OntopLensesCompilerVisitor.quoted(effectiveKeys.get(i))).append(" ASC NULLS LAST");
            }
        }
        String passExpr = combinedFilter.isEmpty()
                ? "1"
                : "CASE WHEN (" + combinedFilter + ") THEN 1 ELSE 0 END";
        String querySql = "SELECT *, " + passExpr + " AS \"__dy_pass\" FROM " + quotedTable + orderSql + " LIMIT " + limit;

        List<RowState> rawRows = new ArrayList<>();
        try (Statement st = conn.createStatement()) {
            st.setQueryTimeout(15);
            try (ResultSet rs = st.executeQuery(querySql)) {
                ResultSetMetaData md = rs.getMetaData();
                int idx = 0;
                while (rs.next()) {
                    idx++;
                    Map<String, String> cells = new LinkedHashMap<>();
                    int passFlag = 1;
                    for (int i = 1; i <= md.getColumnCount(); i++) {
                        String colName = md.getColumnLabel(i);
                        Object obj = rs.getObject(i);
                        if ("__dy_pass".equals(colName)) {
                            passFlag = (obj instanceof Number) ? ((Number) obj).intValue() : 0;
                            continue;
                        }
                        String formattedCell;
                        if (obj == null) {
                            formattedCell = null;
                        } else if (obj instanceof java.time.OffsetDateTime) {
                            java.time.OffsetDateTime odt = (java.time.OffsetDateTime) obj;
                            formattedCell = odt.getNano() == 0
                                    ? java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX").format(odt)
                                    : java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(odt);
                        } else {
                            formattedCell = obj.toString();
                        }
                        cells.put(colName, formattedCell);
                    }
                    Map<String, String> keyMap = new LinkedHashMap<>();
                    List<String> keyParts = new ArrayList<>();
                    for (String k : effectiveKeys) {
                        String v = cells.get(k);
                        keyMap.put(k, v == null ? "" : v);
                        keyParts.add(k + "=" + (v == null ? "NULL" : v));
                    }
                    String keyDisplay = keyParts.isEmpty() ? ("row#" + idx) : String.join(" | ", keyParts);
                    String anchorKey = "sha256:" + sha256Hex(spec.id + "\n" + sourceNode.id + "\n" + keyDisplay);
                    String baseHash = sha256Hex(mapper.writeValueAsString(cells));
                    rawRows.add(new RowState(anchorKey, keyDisplay, baseHash, keyMap, cells, passFlag == 1));
                }
            }
        } catch (SQLException e) {
            String msg = StudioToolValidationException.sanitizeSqlMessage(e.getMessage());
            warnArr.add("SQL preview error on node '" + focusNode.id + "': " + msg
                    + (columns.isEmpty() ? "" : " (available columns: " + String.join(", ", columns) + ")"));
            nodeStats.withObjectProperty(focusNode.id).put("skipped", true).put("warning", msg);
            return msg;
        }

        // Apply 3-state override resolution for non-filtered rows (and explicit REJECT_ROW routing).
        int filteredCount = 0;
        List<RowState> survivingRows = new ArrayList<>();
        List<RowState> filteredRows = new ArrayList<>();
        String ruleNodeId = filterNode == null ? "" : filterNode.id;
        String ruleNodeLabel = filterNode == null ? "" : filterNode.label;
        Map<String, OverrideStore.OverrideEntry> ovMap = overrides == null ? Map.of() : overrides.byAnchor;

        for (RowState row : rawRows) {
            OverrideStore.OverrideEntry ov = ovMap.get(row.anchorKey);
            if (!row.passedFilter) {
                row.status = "Filtered";
                row.reasonCode = "FILTER_EXCLUDED";
                row.diagnosticMessage = "Excluded by " + (ruleNodeLabel.isEmpty() ? "rule" : ruleNodeLabel)
                        + ": " + combinedFilter;
                if (filteredRows.size() < FILTERED_SAMPLE_LIMIT) {
                    filteredRows.add(row);
                }
                filteredCount++;
                continue;
            }
            if (ov != null) {
                boolean expectedMatchesCurrent = matchesExpected(row.originalCells, ov.expectedOriginalValues);
                boolean ruleMatchesPatch = matchesExpected(row.originalCells, ov.cellPatches);
                if ("REJECT_ROW".equals(ov.decision)) {
                    if (expectedMatchesCurrent) {
                        row.overrideState = "REJECTED";
                        row.status = "Rejected";
                        row.reasonCode = "REJECT_ROW";
                        row.diagnosticMessage = "Rejected by human review override.";
                        filteredRows.add(row);
                        filteredCount++;
                        continue;
                    } else {
                        row.overrideState = "STALE_OVERRIDE_CONFLICT";
                        row.reasonCode = "STALE_OVERRIDE_CONFLICT";
                        row.diagnosticMessage = "Source row changed since REJECT_ROW override was recorded.";
                    }
                } else if ("PATCH_AND_ACCEPT".equals(ov.decision)) {
                    if (expectedMatchesCurrent) {
                        for (Map.Entry<String, String> p : ov.cellPatches.entrySet()) {
                            row.currentCells.put(p.getKey(), p.getValue());
                        }
                        row.overrideState = "APPLIED";
                        row.status = "HumanModified";
                    } else if (ruleMatchesPatch && !ov.cellPatches.isEmpty()) {
                        row.overrideState = "SUPERSEDED_BY_RULE";
                        row.status = "RuleTransformed";
                    } else {
                        row.overrideState = "STALE_OVERRIDE_CONFLICT";
                        row.reasonCode = "STALE_OVERRIDE_CONFLICT";
                        row.diagnosticMessage = "Source mutated to a new value after manual patch; review conflict before merging.";
                    }
                }
            } else if (!combinedFilter.isEmpty()) {
                row.status = "RuleTransformed";
            }
            survivingRows.add(row);
        }

        // Batch W3C SHACL validation over surviving rows via RDF4J ShaclSail.
        Map<String, List<Diagnostic>> diagsByAnchor = new LinkedHashMap<>();
        for (RowState row : survivingRows) {
            if ("STALE_OVERRIDE_CONFLICT".equals(row.overrideState)) {
                diagsByAnchor.computeIfAbsent(row.anchorKey, k -> new ArrayList<>())
                        .add(new Diagnostic("STALE_OVERRIDE_CONFLICT", "", row.diagnosticMessage, "Violation"));
            }
            for (String nn : nonNullCols) {
                if (columns.contains(nn)) {
                    String val = row.currentCells.get(nn);
                    if (val == null || val.isBlank()) {
                        diagsByAnchor.computeIfAbsent(row.anchorKey, k -> new ArrayList<>())
                                .add(new Diagnostic("NON_NULL_CONSTRAINT", nn,
                                        "Column '" + nn + "' is required (non-null).", "Violation"));
                    }
                }
            }
        }
        runShaclValidation(projectRoot, spec, outputNode, survivingRows, columns, colTypes, diagsByAnchor);

        int primaryCount = 0;
        int errorCount = 0;
        Map<String, Integer> colErrorCounts = new LinkedHashMap<>();
        Map<String, Integer> colNonNullCounts = new LinkedHashMap<>();
        for (String col : columns) {
            colErrorCounts.put(col, 0);
            colNonNullCounts.put(col, 0);
        }

        for (RowState row : survivingRows) {
            List<Diagnostic> diags = diagsByAnchor.getOrDefault(row.anchorKey, List.of());
            for (String col : columns) {
                String val = row.currentCells.get(col);
                if (val != null && !val.isBlank()) {
                    colNonNullCounts.put(col, colNonNullCounts.get(col) + 1);
                }
            }
            if (!diags.isEmpty()) {
                errorCount++;
                row.reasonCode = diags.get(0).code;
                row.diagnosticMessage = diags.get(0).message;
                for (Diagnostic d : diags) {
                    if (!d.column.isEmpty() && colErrorCounts.containsKey(d.column)) {
                        colErrorCounts.put(d.column, colErrorCounts.get(d.column) + 1);
                    }
                }
                if (emitToMainBuffers) {
                    ObjectNode node = rowToJson(row, focusNode.id, mapper);
                    ArrayNode dArr = node.putArray("diagnostics");
                    for (Diagnostic d : diags) {
                        dArr.addObject()
                                .put("code", d.code)
                                .put("column", d.column)
                                .put("message", d.message)
                                .put("severity", d.severity);
                    }
                    errorArr.add(node);
                }
            } else {
                primaryCount++;
                if (emitToMainBuffers) {
                    primaryArr.add(rowToJson(row, focusNode.id, mapper));
                }
            }
        }

        if (emitToMainBuffers) {
            for (String col : columns) {
                columnsArr.add(col);
                int total = survivingRows.size();
                int nonNull = colNonNullCounts.get(col);
                int errs = colErrorCounts.get(col);
                double nonNullRatio = total == 0 ? 1.0 : Math.round((nonNull * 1000.0) / total) / 1000.0;
                double validRatio = total == 0 ? 1.0 : Math.round(((Math.max(0, total - errs)) * 1000.0) / total) / 1000.0;
                qualityArr.addObject()
                        .put("column", col)
                        .put("type", colTypes.getOrDefault(col, "VARCHAR"))
                        .put("nonNullRatio", nonNullRatio)
                        .put("validRatio", validRatio)
                        .put("errorCount", errs)
                        .put("totalRows", total);
            }
            for (RowState fRow : filteredRows) {
                ObjectNode fj = rowToJson(fRow, focusNode.id, mapper);
                fj.put("excludedByNodeId", "REJECT_ROW".equals(fRow.reasonCode) ? focusNode.id : ruleNodeId);
                fj.put("excludedByNodeLabel", "REJECT_ROW".equals(fRow.reasonCode) ? "Human Override" : ruleNodeLabel);
                fj.put("filterCondition", "REJECT_ROW".equals(fRow.reasonCode) ? "REJECT_ROW" : combinedFilter);
                filteredArr.add(fj);
            }
            for (RowState oRow : rawRows) {
                originalArr.add(rowToJson(oRow, focusNode.id, mapper));
            }
        }

        ObjectNode stat = nodeStats.withObjectProperty(focusNode.id);
        stat.put("track", "sql-relation")
                .put("primaryCount", primaryCount)
                .put("errorCount", errorCount)
                .put("filteredCount", filteredCount)
                .put("originalCount", rawRows.size());
        return "";
    }

    private static void runShaclValidation(Path projectRoot,
                                           PipelineSpec spec,
                                           PipelineSpec.PipelineNode outputNode,
                                           List<RowState> rows,
                                           List<String> columns,
                                           Map<String, String> colTypes,
                                           Map<String, List<Diagnostic>> diagsByAnchor) {
        if (rows.isEmpty()) return;
        String targetClass = outputNode == null ? "https://example.org/dy-ontop/Row"
                : outputNode.config.path("targetClassIri").asText("https://example.org/dy-ontop/Row");
        StringBuilder shapesTtl = new StringBuilder();
        shapesTtl.append("@prefix sh: <http://www.w3.org/ns/shacl#> .\n");
        shapesTtl.append("@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n\n");

        Map<String, String> propToCol = new LinkedHashMap<>();
        Map<String, String> colToProp = new LinkedHashMap<>();
        Map<String, String> colToDt = new LinkedHashMap<>();
        List<JsonNode> rules = new ArrayList<>();
        if (outputNode != null && outputNode.config.path("shaclRules").isArray()) {
            for (JsonNode r : outputNode.config.path("shaclRules")) rules.add(r);
        }
        String customShapesFile = outputNode == null ? "" : outputNode.config.path("shaclShapesFile").asText("").trim();
        String customShapesText = "";
        if (!customShapesFile.isEmpty()) {
            try {
                Path sf = StudioSourceSupport.projectLocalFile(projectRoot, customShapesFile);
                if (Files.isRegularFile(sf, LinkOption.NOFOLLOW_LINKS)) {
                    customShapesText = new String(StudioSourceSupport.readProjectBytes(sf, 256 * 1024), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
                // Handled gracefully below.
            }
        }
        if (outputNode != null && outputNode.config.path("propertyMappings").isArray()) {
            for (JsonNode pm : outputNode.config.path("propertyMappings")) {
                String c = pm.path("column").asText("").trim();
                String p = pm.path("propertyIri").asText("").trim();
                if (!c.isEmpty() && !p.isEmpty()) {
                    colToProp.put(c, p);
                    propToCol.put(p, c);
                    if (!pm.path("datatype").asText("").isBlank()) {
                        colToDt.put(c, pm.path("datatype").asText().trim());
                    }
                }
            }
        }
        for (String col : columns) {
            if (!colToProp.containsKey(col)) {
                String p = "https://example.org/dy-ontop/prop/" + PipelineSpec.sqlSafeIdentifierPart(col);
                colToProp.put(col, p);
                propToCol.put(p, col);
            }
        }

        boolean hasGeneratedShapes = !rules.isEmpty();
        if (hasGeneratedShapes) {
            shapesTtl.append("<https://example.org/dy-ontop/shape/").append(PipelineSpec.sqlSafeIdentifierPart(spec.id))
                    .append("> a sh:NodeShape ;\n  sh:targetClass <").append(targetClass).append("> ");
            for (JsonNode rule : rules) {
                String col = rule.path("column").asText("").trim();
                String propIri = rule.path("propertyIri").asText("").trim();
                if (propIri.isEmpty() && !col.isEmpty()) propIri = colToProp.getOrDefault(col, "");
                if (propIri.isEmpty()) continue;
                if (!col.isEmpty()) {
                    propToCol.put(propIri, col);
                    colToProp.put(col, propIri);
                }
                shapesTtl.append(";\n  sh:property [\n    sh:path <").append(propIri).append(">");
                if (rule.has("minCount") && rule.path("minCount").isIntegralNumber()) {
                    shapesTtl.append(" ;\n    sh:minCount ").append(rule.path("minCount").asInt());
                }
                String dt = rule.path("datatype").asText("").trim();
                if (!dt.isEmpty()) {
                    shapesTtl.append(" ;\n    sh:datatype <").append(dt).append(">");
                    if (!col.isEmpty()) colToDt.put(col, dt);
                }
                if (rule.has("minInclusive") && rule.path("minInclusive").isNumber()) {
                    shapesTtl.append(" ;\n    sh:minInclusive ").append(rule.path("minInclusive").asText());
                }
                if (rule.has("maxInclusive") && rule.path("maxInclusive").isNumber()) {
                    shapesTtl.append(" ;\n    sh:maxInclusive ").append(rule.path("maxInclusive").asText());
                }
                if (!rule.path("pattern").asText("").isBlank()) {
                    shapesTtl.append(" ;\n    sh:pattern \"")
                            .append(rule.path("pattern").asText().replace("\\", "\\\\").replace("\"", "\\\""))
                            .append("\"");
                }
                shapesTtl.append("\n  ] ");
            }
            shapesTtl.append(".\n");
        }
        String finalShapes = customShapesText.isEmpty() ? (hasGeneratedShapes ? shapesTtl.toString() : "")
                : (hasGeneratedShapes ? shapesTtl + "\n" + customShapesText : customShapesText);
        if (finalShapes.isEmpty()) return;

        Model dataModel = new LinkedHashModel();
        Map<String, String> focusToAnchor = new LinkedHashMap<>();
        IRI classIri = VALUES.createIRI(targetClass);
        for (RowState row : rows) {
            IRI focus = VALUES.createIRI("https://example.org/dy-ontop/row/" +
                    row.anchorKey.replace("sha256:", ""));
            focusToAnchor.put(focus.stringValue(), row.anchorKey);
            dataModel.add(focus, RDF.TYPE, classIri);
            for (Map.Entry<String, String> cell : row.currentCells.entrySet()) {
                String col = cell.getKey();
                String rawVal = cell.getValue();
                if (rawVal == null || rawVal.isBlank()) continue;
                String propIriStr = colToProp.get(col);
                if (propIriStr == null) continue;
                IRI propIri = VALUES.createIRI(propIriStr);
                String dt = colToDt.getOrDefault(col, inferXsdType(colTypes.getOrDefault(col, "")));
                Literal lit = toTypedLiteral(rawVal, dt);
                dataModel.add(focus, propIri, lit);
            }
        }

        ShaclSail shaclSail = new ShaclSail(new MemoryStore());
        SailRepository repo = new SailRepository(shaclSail);
        repo.init();
        try (SailRepositoryConnection conn = repo.getConnection()) {
            conn.begin();
            conn.add(new StringReader(finalShapes), "", RDFFormat.TURTLE, RDF4J.SHACL_SHAPE_GRAPH);
            conn.commit();

            conn.begin();
            conn.add(dataModel);
            try {
                conn.commit();
            } catch (RepositoryException ex) {
                Throwable cause = ex.getCause();
                if (cause instanceof ShaclSailValidationException) {
                    Model report = ((ShaclSailValidationException) cause).validationReportAsModel();
                    for (org.eclipse.rdf4j.model.Statement st : report.filter(null, RDF.TYPE, SHACL.VALIDATION_RESULT)) {
                        Resource vr = st.getSubject();
                        String focus = firstString(report, vr, SHACL.FOCUS_NODE);
                        String path = firstString(report, vr, SHACL.RESULT_PATH);
                        String severity = firstString(report, vr, SHACL.RESULT_SEVERITY);
                        String msg = firstString(report, vr, SHACL.RESULT_MESSAGE);
                        String component = firstString(report, vr, SHACL.SOURCE_CONSTRAINT_COMPONENT);
                        String anchor = focusToAnchor.get(focus);
                        if (anchor != null) {
                            String col = propToCol.getOrDefault(path, "");
                            String code = localName(component.isEmpty() ? "SHACL_VIOLATION" : component);
                            String message = msg.isEmpty()
                                    ? ("SHACL " + code + (col.isEmpty() ? "" : " on '" + col + "'"))
                                    : msg;
                            List<Diagnostic> existing = diagsByAnchor.computeIfAbsent(anchor, k -> new ArrayList<>());
                            boolean duplicate = existing.stream().anyMatch(d -> d.column.equals(col) && d.code.equals("NON_NULL_CONSTRAINT") && code.toLowerCase(Locale.ROOT).contains("mincount"));
                            if (!duplicate) {
                                existing.add(new Diagnostic(code, col, message, localName(severity.isEmpty() ? "Violation" : severity)));
                            }
                        }
                    }
                }
                conn.rollback();
            }
        } catch (Exception ignored) {
            // Do not crash preview if user supplies an incomplete custom SHACL shapes draft.
        } finally {
            repo.shutDown();
        }
    }

    private static Literal toTypedLiteral(String raw, String dtIri) {
        if (dtIri == null || dtIri.isEmpty() || XSD.STRING.stringValue().equals(dtIri)) {
            return VALUES.createLiteral(raw);
        }
        try {
            if (XSD.DOUBLE.stringValue().equals(dtIri)) return VALUES.createLiteral(Double.parseDouble(raw));
            if (XSD.DECIMAL.stringValue().equals(dtIri)) return VALUES.createLiteral(new java.math.BigDecimal(raw));
            if (XSD.INTEGER.stringValue().equals(dtIri) || XSD.INT.stringValue().equals(dtIri) || XSD.LONG.stringValue().equals(dtIri)) {
                return VALUES.createLiteral(Long.parseLong(raw));
            }
            if (XSD.BOOLEAN.stringValue().equals(dtIri)) return VALUES.createLiteral(Boolean.parseBoolean(raw));
        } catch (NumberFormatException ignored) {
            // Preserve invalid value with string datatype so sh:datatype catches it!
            return VALUES.createLiteral(raw);
        }
        return VALUES.createLiteral(raw, VALUES.createIRI(dtIri));
    }

    private static String inferXsdType(String duckType) {
        String upper = duckType.toUpperCase(Locale.ROOT);
        if (upper.contains("DOUBLE") || upper.contains("FLOAT")) return XSD.DOUBLE.stringValue();
        if (upper.contains("INT")) return XSD.INTEGER.stringValue();
        if (upper.contains("BOOL")) return XSD.BOOLEAN.stringValue();
        if (upper.contains("DECIMAL") || upper.contains("NUMERIC")) return XSD.DECIMAL.stringValue();
        return XSD.STRING.stringValue();
    }

    private static final class OntopVerification {
        final String sqlPlan;
        final int tripleCount;

        OntopVerification(String sqlPlan, int tripleCount) {
            this.sqlPlan = sqlPlan;
            this.tripleCount = tripleCount;
        }
    }

    private static OntopVerification verifyWithOntop(Path dbFile, String ontologyTtl, String obdaText, String lensesJson) throws Exception {
        Properties props = new Properties();
        props.setProperty("jdbc.url", "jdbc:duckdb:" + dbFile);
        props.setProperty("jdbc.driver", "org.duckdb.DuckDBDriver");
        props.setProperty("ontop.queryLogging", "false");
        OntopSQLOWLAPIConfiguration config = OntopSQLOWLAPIConfiguration.defaultBuilder()
                .properties(props)
                .ontologyReader(new StringReader(ontologyTtl))
                .lensesReader(new StringReader(lensesJson))
                .nativeOntopMappingReader(new StringReader(obdaText))
                .build();
        OntopRepository repo = OntopRepository.defaultRepository(config);
        repo.init();
        try (var conn = repo.getConnection()) {
            String sparql = "SELECT ?s ?p ?o WHERE { ?s ?p ?o } LIMIT 50";
            String plan = conn.reformulate("SELECT ?s ?p ?o WHERE { ?s ?p ?o } LIMIT 5",
                    com.google.common.collect.ImmutableMultimap.of());
            int count = 0;
            TupleQuery query = conn.prepareTupleQuery(QueryLanguage.SPARQL, sparql);
            try (TupleQueryResult results = query.evaluate()) {
                while (results.hasNext()) {
                    results.next();
                    count++;
                }
            }
            return new OntopVerification(plan, count);
        } finally {
            repo.close();
        }
    }

    private static String buildMinimalOntologyForCompiled(PipelineSpec spec) {
        Set<String> classes = new LinkedHashSet<>();
        Set<String> dataProps = new LinkedHashSet<>();
        for (PipelineSpec.PipelineNode n : spec.nodes) {
            if ("ontology-output".equals(n.kind) && "sql-relation".equals(n.track)) {
                String cls = n.config.path("targetClassIri").asText("").trim();
                if (!cls.isEmpty()) classes.add(cls);
                for (JsonNode pm : n.config.path("propertyMappings")) {
                    String p = pm.path("propertyIri").asText("").trim();
                    if (!p.isEmpty() && !p.startsWith("http://www.w3.org/2000/01/rdf-schema#")) {
                        dataProps.add(p);
                    }
                }
            }
        }
        StringBuilder ttl = new StringBuilder();
        ttl.append("@prefix owl: <http://www.w3.org/2002/07/owl#> .\n");
        ttl.append("@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n\n");
        for (String c : classes) ttl.append("<").append(c).append("> a owl:Class .\n");
        for (String p : dataProps) ttl.append("<").append(p).append("> a owl:DatatypeProperty .\n");
        return ttl.toString();
    }

    private static Set<String> materializeBaseTables(Connection duckConn,
                                                     Path projectRoot,
                                                     Path dataDir,
                                                     Map<String, SourceDescriptor> sqlSourceByNode,
                                                     Map<String, List<String>> baseRelByNode,
                                                     ArrayNode warnArr,
                                                     ObjectNode nodeStats) {
        Set<String> materialized = new LinkedHashSet<>();
        for (Map.Entry<String, SourceDescriptor> entry : sqlSourceByNode.entrySet()) {
            String nodeId = entry.getKey();
            SourceDescriptor sd = entry.getValue();
            String tableName = OntopLensesCompilerVisitor.stripQuotes(baseRelByNode.get(nodeId).get(0));
            if (sd.kind() == SourceKind.DUCKDB_STRUCTURED) {
                try {
                    String rel = sd.config().path("path").asText("");
                    Path file = StudioSourceSupport.projectLocalFile(projectRoot, rel).toRealPath();
                    String escaped = "'" + file.toString().replace("'", "''") + "'";
                    String format = sd.config().path("format").asText("").toLowerCase(Locale.ROOT);
                    String reader;
                    if ("parquet".equals(format) || rel.toLowerCase(Locale.ROOT).endsWith(".parquet")) {
                        reader = "read_parquet(" + escaped + ")";
                    } else if ("json".equals(format) || "jsonl".equals(format) || rel.toLowerCase(Locale.ROOT).endsWith(".json")
                            || rel.toLowerCase(Locale.ROOT).endsWith(".jsonl")) {
                        reader = "read_json_auto(" + escaped + ")";
                    } else {
                        reader = "read_csv_auto(" + escaped + ")";
                    }
                    try (Statement st = duckConn.createStatement()) {
                        st.execute("CREATE OR REPLACE TABLE " + OntopLensesCompilerVisitor.quoted(tableName)
                                + " AS SELECT * FROM " + reader);
                    }
                    materialized.add(nodeId);
                } catch (Exception e) {
                    String msg = StudioToolValidationException.sanitizeSqlMessage(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    warnArr.add("Structured source '" + nodeId + "' skipped during preview: " + msg);
                    nodeStats.withObjectProperty(nodeId).put("skipped", true).put("warning", msg);
                }
            } else if (sd.kind() == SourceKind.VKG_RELATIONAL) {
                String explicitTable = tableName;
                boolean isDefaultFallback = explicitTable.equals(PipelineSpec.sqlSafeIdentifierPart("src_" + nodeId));
                if (isDefaultFallback || explicitTable.isBlank()) {
                    String msg = "VKG source '" + sd.id() + "' has no explicit table configured on node '" + nodeId + "'; skipping SQL preview.";
                    warnArr.add(msg);
                    nodeStats.withObjectProperty(nodeId).put("skipped", true).put("warning", msg);
                    continue;
                }
                if ("auth-required".equalsIgnoreCase(sd.status())) {
                    String secretEnv = System.getenv("DYONTOP_JDBC_PASSWORD");
                    if (secretEnv == null || secretEnv.isEmpty()) {
                        String msg = "VKG source '" + sd.id() + "' requires session credentials; skipping SQL preview.";
                        warnArr.add(msg);
                        nodeStats.withObjectProperty(nodeId).put("skipped", true).put("warning", msg);
                        continue;
                    }
                }
                try {
                    String url = sd.config().path("jdbcUrl").asText("").strip();
                    if (url.startsWith("jdbc:duckdb:")) {
                        String rest = url.substring("jdbc:duckdb:".length()).strip();
                        if (!rest.isEmpty() && !rest.equals(":memory:") && !Path.of(rest).isAbsolute()) {
                            url = "jdbc:duckdb:" + StudioSourceSupport.projectLocalFile(projectRoot, rest).toRealPath();
                        }
                    }
                    Properties jdbcProps = new Properties();
                    jdbcProps.setProperty("jdbc.url", url);
                    String drv = sd.config().path("driver").asText("").strip();
                    if (!drv.isBlank()) {
                        jdbcProps.setProperty("jdbc.driver", drv.equals("duckdb") ? "org.duckdb.DuckDBDriver" : drv);
                    }
                    String user = sd.config().path("username").asText("").strip();
                    if (!user.isBlank()) jdbcProps.setProperty("jdbc.user", user);
                    String pwd = System.getenv("DYONTOP_JDBC_PASSWORD");
                    if (pwd != null && !pwd.isEmpty()) jdbcProps.setProperty("jdbc.password", pwd);

                    try (Connection srcConn = StudioSourceSupport.openJdbcConnection(dataDir, jdbcProps)) {
                        try { srcConn.setReadOnly(true); } catch (Exception ignored) {}
                        String srcQuote = srcConn.getMetaData().getIdentifierQuoteString();
                        String quotedSrcTable = quoteDotted(explicitTable, srcQuote);
                        try (Statement srcSt = srcConn.createStatement()) {
                            srcSt.setQueryTimeout(10);
                            try (ResultSet rs = srcSt.executeQuery("SELECT * FROM " + quotedSrcTable + " LIMIT " + HARD_MAX_LIMIT)) {
                                ResultSetMetaData md = rs.getMetaData();
                                int colCount = md.getColumnCount();
                                StringBuilder ddl = new StringBuilder("CREATE OR REPLACE TABLE ")
                                        .append(OntopLensesCompilerVisitor.quoted(tableName)).append(" (");
                                StringBuilder ins = new StringBuilder("INSERT INTO ")
                                        .append(OntopLensesCompilerVisitor.quoted(tableName)).append(" VALUES (");
                                for (int i = 1; i <= colCount; i++) {
                                    if (i > 1) { ddl.append(", "); ins.append(", "); }
                                    ddl.append(OntopLensesCompilerVisitor.quoted(md.getColumnLabel(i))).append(" VARCHAR");
                                    ins.append("?");
                                }
                                ddl.append(")");
                                ins.append(")");
                                try (Statement dstSt = duckConn.createStatement()) {
                                    dstSt.execute(ddl.toString());
                                }
                                try (var ps = duckConn.prepareStatement(ins.toString())) {
                                    while (rs.next()) {
                                        for (int i = 1; i <= colCount; i++) {
                                            Object v = rs.getObject(i);
                                            if (v == null) ps.setNull(i, java.sql.Types.VARCHAR);
                                            else ps.setString(i, v.toString());
                                        }
                                        ps.addBatch();
                                    }
                                    ps.executeBatch();
                                }
                                materialized.add(nodeId);
                            }
                        }
                    }
                } catch (Exception e) {
                    String msg = StudioToolValidationException.sanitizeSqlMessage(
                            e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                    warnArr.add("VKG source '" + sd.id() + "' skipped during preview: " + msg);
                    nodeStats.withObjectProperty(nodeId).put("skipped", true).put("warning", msg);
                }
            }
        }
        return materialized;
    }

    private static String quoteDotted(String table, String quote) {
        String q = (quote == null || quote.isBlank()) ? "\"" : quote;
        String[] parts = table.split("\\.");
        List<String> quoted = new ArrayList<>(parts.length);
        for (String part : parts) {
            String stripped = OntopLensesCompilerVisitor.stripQuotes(part.trim());
            quoted.add(q + stripped.replace(q, q + q) + q);
        }
        return String.join(".", quoted);
    }

    private static void configureDuckDb(Connection conn) {
        try (Statement st = conn.createStatement()) {
            st.execute("SET autoinstall_known_extensions = false");
            st.execute("SET allow_community_extensions = false");
        } catch (SQLException ignored) {
            // Optional setting.
        }
    }

    private static ObjectNode rowToJson(RowState row, String nodeId, ObjectMapper mapper) {
        ObjectNode out = mapper.createObjectNode()
                .put("rowAnchorKey", row.anchorKey)
                .put("originTrack", "sql-relation")
                .put("nodeId", nodeId)
                .put("keyDisplay", row.keyDisplay)
                .put("baseValueHash", row.baseValueHash)
                .put("status", row.status)
                .put("overrideState", row.overrideState);
        if (!row.reasonCode.isEmpty()) out.put("reasonCode", row.reasonCode);
        if (!row.diagnosticMessage.isEmpty()) out.put("diagnosticMessage", row.diagnosticMessage);
        ObjectNode keyObj = out.putObject("keyValues");
        for (Map.Entry<String, String> e : row.keyValues.entrySet()) keyObj.put(e.getKey(), e.getValue());
        ObjectNode origObj = out.putObject("originalCells");
        for (Map.Entry<String, String> e : row.originalCells.entrySet()) {
            if (e.getValue() == null) origObj.putNull(e.getKey());
            else origObj.put(e.getKey(), e.getValue());
        }
        ObjectNode curObj = out.putObject("cells");
        for (Map.Entry<String, String> e : row.currentCells.entrySet()) {
            if (e.getValue() == null) curObj.putNull(e.getKey());
            else curObj.put(e.getKey(), e.getValue());
        }
        return out;
    }

    private static boolean matchesExpected(Map<String, String> actual, Map<String, String> expected) {
        if (expected == null || expected.isEmpty()) return true;
        for (Map.Entry<String, String> e : expected.entrySet()) {
            String act = actual.get(e.getKey());
            String exp = e.getValue();
            if (Objects.equals(normalizeEmpty(act), normalizeEmpty(exp))) continue;
            return false;
        }
        return true;
    }

    private static String normalizeEmpty(String s) {
        return (s == null || s.isEmpty()) ? null : s;
    }

    private static PipelineSpec.PipelineNode resolveActiveNode(PipelineSpec spec, String requestedId) {
        if (requestedId != null && !requestedId.isBlank()) {
            PipelineSpec.PipelineNode found = spec.nodeById(requestedId);
            if (found != null) return found;
        }
        PipelineSpec.PipelineNode sqlOut = findFirstSqlNode(spec, "ontology-output");
        if (sqlOut != null) return sqlOut;
        return spec.nodes.isEmpty() ? null : spec.nodes.get(0);
    }

    private static PipelineSpec.PipelineNode findFirstSqlNode(PipelineSpec spec, String kind) {
        for (PipelineSpec.PipelineNode n : spec.nodes) {
            if ("sql-relation".equals(n.track) && kind.equals(n.kind)) return n;
        }
        return null;
    }

    private static PipelineSpec.PipelineNode findUpstreamSource(PipelineSpec spec, PipelineSpec.PipelineNode node) {
        if ("source".equals(node.kind)) return node;
        for (PipelineSpec.PipelineNode in : spec.incomingNodes(node.id)) {
            if ("sql-relation".equals(in.track)) {
                PipelineSpec.PipelineNode src = findUpstreamSource(spec, in);
                if (src != null) return src;
            }
        }
        return null;
    }

    private static PipelineSpec.PipelineNode findDownstreamSqlOutput(PipelineSpec spec, PipelineSpec.PipelineNode node) {
        if ("ontology-output".equals(node.kind)) return node;
        for (PipelineSpec.PipelineNode out : spec.outgoingNodes(node.id)) {
            if ("sql-relation".equals(out.track)) {
                PipelineSpec.PipelineNode found = findDownstreamSqlOutput(spec, out);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static List<PipelineSpec.PipelineNode> upstreamSqlChain(PipelineSpec spec, PipelineSpec.PipelineNode target) {
        Set<String> included = new LinkedHashSet<>();
        collectAncestors(spec, target.id, included);
        List<PipelineSpec.PipelineNode> chain = new ArrayList<>();
        for (PipelineSpec.PipelineNode n : spec.topologicalOrder()) {
            if (included.contains(n.id)) chain.add(n);
        }
        return chain;
    }

    private static void collectAncestors(PipelineSpec spec, String nodeId, Set<String> out) {
        if (!out.add(nodeId)) return;
        for (PipelineSpec.PipelineNode in : spec.incomingNodes(nodeId)) {
            if ("sql-relation".equals(in.track)) collectAncestors(spec, in.id, out);
        }
    }

    private static List<String> readStringArray(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode item : node) {
                if (item.isTextual() && !item.asText().isBlank()) out.add(item.asText().trim());
            }
        }
        return out;
    }

    private static String firstString(Model model, Resource subject, IRI predicate) {
        for (Value val : model.filter(subject, predicate, null).objects()) {
            return val.stringValue();
        }
        return "";
    }

    private static String localName(String iri) {
        int hash = iri.lastIndexOf('#');
        int slash = iri.lastIndexOf('/');
        int idx = Math.max(hash, slash);
        return idx >= 0 && idx + 1 < iri.length() ? iri.substring(idx + 1) : iri;
    }

    public static String docChoiceAnchorKey(String pipelineId, String choiceId, String sectionIri) {
        return sha256Hex((pipelineId == null ? "" : pipelineId)
                + "\ndoc\n" + (choiceId == null ? "" : choiceId)
                + "\n" + (sectionIri == null ? "" : sectionIri));
    }

    public static String sha256Hex(String text) {
        return Hashing.sha256().hashString(text, StandardCharsets.UTF_8).toString();
    }

    private static void deleteRecursively(Path root) {
        if (root == null || !Files.exists(root)) return;
        try {
            List<Path> all = new ArrayList<>();
            try (var walk = Files.walk(root)) {
                walk.forEach(all::add);
            }
            all.sort(Comparator.reverseOrder());
            for (Path p : all) {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            }
        } catch (IOException ignored) {}
    }

    @SuppressWarnings("unused")
    private static boolean isSafeCol(String name) {
        return name != null && SAFE_COLUMN.matcher(name).matches();
    }

    private static final class Diagnostic {
        final String code;
        final String column;
        final String message;
        final String severity;

        Diagnostic(String code, String column, String message, String severity) {
            this.code = code;
            this.column = column == null ? "" : column;
            this.message = message;
            this.severity = severity;
        }
    }

    private static final class RowState {
        final String anchorKey;
        final String keyDisplay;
        final String baseValueHash;
        final Map<String, String> keyValues;
        final Map<String, String> originalCells;
        final Map<String, String> currentCells;
        final boolean passedFilter;
        String status = "NotModified";
        String overrideState = "NONE";
        String reasonCode = "";
        String diagnosticMessage = "";

        RowState(String anchorKey, String keyDisplay, String baseValueHash,
                 Map<String, String> keyValues, Map<String, String> cells, boolean passedFilter) {
            this.anchorKey = anchorKey;
            this.keyDisplay = keyDisplay;
            this.baseValueHash = baseValueHash;
            this.keyValues = keyValues;
            this.originalCells = new LinkedHashMap<>(cells);
            this.currentCells = new LinkedHashMap<>(cells);
            this.passedFilter = passedFilter;
        }
    }
}
