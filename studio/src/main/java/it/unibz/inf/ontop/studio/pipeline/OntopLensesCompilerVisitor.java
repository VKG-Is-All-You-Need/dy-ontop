package it.unibz.inf.ontop.studio.pipeline;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Compiles Track A (sql-relation) nodes of a PipelineSpec into canonical Ontop 5 JsonLenses,
 * companion OBDA read mappings, and W3C SHACL shapes Turtle.
 */
public final class OntopLensesCompilerVisitor {
    public static final class OverrideRow {
        public final String rowAnchorKey;
        public final Map<String, String> keyValues;
        public final Map<String, String> cellPatches;
        public final boolean rejected;

        public OverrideRow(String rowAnchorKey, Map<String, String> keyValues,
                           Map<String, String> cellPatches, boolean rejected) {
            this.rowAnchorKey = rowAnchorKey;
            this.keyValues = keyValues == null ? Map.of() : keyValues;
            this.cellPatches = cellPatches == null ? Map.of() : cellPatches;
            this.rejected = rejected;
        }
    }

    public static final class CompileResult {
        public final ObjectNode lensesJson;
        public final String lensesText;
        public final String obdaMapping;
        public final String shapesTurtle;
        public final Map<String, List<String>> nodeToRelation;
        public final Map<String, Integer> nodeLevel;
        public final List<String> warnings;

        CompileResult(ObjectNode lensesJson, String lensesText, String obdaMapping,
                      String shapesTurtle, Map<String, List<String>> nodeToRelation,
                      Map<String, Integer> nodeLevel, List<String> warnings) {
            this.lensesJson = lensesJson;
            this.lensesText = lensesText;
            this.obdaMapping = obdaMapping;
            this.shapesTurtle = shapesTurtle;
            this.nodeToRelation = nodeToRelation;
            this.nodeLevel = nodeLevel;
            this.warnings = warnings;
        }
    }

    private static final Pattern NUMERIC_LITERAL = Pattern.compile("-?\\d+(\\.\\d+)?");
    private static final Pattern ISO_NO_SECONDS = Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2})(Z|[+-]\\d{2}:\\d{2})$");

    private OntopLensesCompilerVisitor() {}

    public static CompileResult compile(PipelineSpec spec,
                                        Map<String, List<String>> baseRelationBySourceNodeId,
                                        Map<String, List<OverrideRow>> overridesByNodeId,
                                        ObjectMapper mapper) throws Exception {
        ObjectNode root = mapper.createObjectNode();
        ArrayNode relations = root.putArray("relations");
        Map<String, List<String>> relationByNode = new LinkedHashMap<>();
        Map<String, Integer> levelByNode = new LinkedHashMap<>();
        Map<String, ObjectNode> lensObjectByNode = new LinkedHashMap<>();
        Map<String, Integer> consumerCount = new LinkedHashMap<>();
        for (PipelineSpec.PipelineEdge edge : spec.edges) {
            if ("sql-relation".equals(edge.track)) {
                consumerCount.merge(edge.source, 1, Integer::sum);
            }
        }
        List<String> warnings = new ArrayList<>();
        StringBuilder obdaMappings = new StringBuilder();
        Set<String> usedClasses = new LinkedHashSet<>();
        StringBuilder shapes = new StringBuilder();
        shapes.append("@prefix sh: <http://www.w3.org/ns/shacl#> .\n");
        shapes.append("@prefix xsd: <http://www.w3.org/2001/XMLSchema#> .\n");
        shapes.append("@prefix rdfs: <http://www.w3.org/2000/01/rdf-schema#> .\n\n");

        int shapeCount = 0;
        for (PipelineSpec.PipelineNode node : spec.topologicalOrder()) {
            if (!"sql-relation".equals(node.track)) {
                continue;
            }
            if ("source".equals(node.kind)) {
                List<String> baseRel = baseRelationBySourceNodeId.get(node.id);
                if (baseRel == null || baseRel.isEmpty()) {
                    String fallback = PipelineSpec.sqlSafeIdentifierPart(node.id);
                    baseRel = List.of(quoted(fallback));
                } else {
                    baseRel = quoteRelation(baseRel);
                }
                relationByNode.put(node.id, baseRel);
                levelByNode.put(node.id, 0);
                continue;
            }
            if ("rule-transform".equals(node.kind)) {
                List<PipelineSpec.PipelineNode> inputs = sqlInputs(spec, node.id);
                if (inputs.isEmpty()) {
                    throw new IllegalArgumentException("Rule node '" + node.id + "' requires at least one upstream SQL input.");
                }
                String op = node.config.path("operator").asText("project-filter");
                String lensName = PipelineSpec.lensRelationName(spec.id, node.id);
                List<String> lensId = List.of(quoted("lenses"), quoted(lensName));
                int maxParentLevel = 0;
                for (PipelineSpec.PipelineNode in : inputs) {
                    maxParentLevel = Math.max(maxParentLevel, levelByNode.getOrDefault(in.id, 0));
                }

                ObjectNode lens;
                switch (op) {
                    case "project-filter":
                        lens = compileBasicLens(lensId, inputs.get(0), relationByNode, node.config, mapper);
                        break;
                    case "join":
                        lens = compileJoinLens(lensId, inputs, relationByNode, node.config, mapper);
                        break;
                    case "flatten":
                        lens = compileFlattenLens(lensId, inputs.get(0), relationByNode, node.config, mapper);
                        break;
                    case "union":
                        lens = compileUnionLens(spec.id, node.id, lensId, inputs, relationByNode,
                                levelByNode, relations, node.config, mapper);
                        break;
                    case "sql":
                        if (maxParentLevel > 0) {
                            throw new IllegalArgumentException(
                                    "SQLLens node '" + node.id + "' cannot stack above another Lens (Level-1 only).");
                        }
                        lens = compileSqlLens(lensId, node.config, mapper, warnings);
                        break;
                    default:
                        throw new IllegalArgumentException("Unsupported rule-transform operator: " + op);
                }
                relations.add(lens);
                lensObjectByNode.put(node.id, lens);

                List<OverrideRow> nodeOverrides = overridesByNodeId == null
                        ? List.of() : overridesByNodeId.getOrDefault(node.id, List.of());
                if (!nodeOverrides.isEmpty()) {
                    Map<String, String> emptyTypes = Map.of();
                    if ("BasicLens".equals(lens.path("type").asText()) && maxParentLevel == 0) {
                        foldOverridesIntoBasicLens(lens, nodeOverrides, emptyTypes);
                    } else {
                        List<String> wrappedId = List.of(quoted("lenses"), quoted(lensName + "__ovr"));
                        ObjectNode wrapper = compileOverrideWrapper(wrappedId, lensId, nodeOverrides, emptyTypes, mapper);
                        if (wrapper != null) {
                            relations.add(wrapper);
                            lensId = wrappedId;
                            maxParentLevel += 1;
                        }
                    }
                }
                relationByNode.put(node.id, lensId);
                levelByNode.put(node.id, maxParentLevel + 1);
                continue;
            }
            if ("ontology-output".equals(node.kind)) {
                List<PipelineSpec.PipelineNode> inputs = sqlInputs(spec, node.id);
                if (inputs.isEmpty()) {
                    throw new IllegalArgumentException("Ontology output node '" + node.id + "' requires an upstream SQL input.");
                }
                String parentId = inputs.get(0).id;
                List<String> targetRel = relationByNode.get(parentId);
                int parentLevel = levelByNode.getOrDefault(parentId, 0);
                ObjectNode parentLens = lensObjectByNode.get(parentId);
                Map<String, String> colDatatypes = extractColumnDatatypes(node.config);
                // Optional human override pushdown attached directly to the output node.
                List<OverrideRow> outOverrides = overridesByNodeId == null
                        ? List.of() : overridesByNodeId.getOrDefault(node.id, List.of());
                List<OverrideRow> obdaOverrides = List.of();
                if (!outOverrides.isEmpty()) {
                    if (parentLens != null
                            && "BasicLens".equals(parentLens.path("type").asText())
                            && parentLevel == 1
                            && consumerCount.getOrDefault(parentId, 0) == 1) {
                        // Case A: Fold directly into exclusive Level-1 BasicLens to avoid Ontop NOT_YET_TYPED_EQ stacking bug.
                        foldOverridesIntoBasicLens(parentLens, outOverrides, colDatatypes);
                    } else if (parentLevel == 0) {
                        // Case B: Emit Level-1 __ovr BasicLens over physical base source table.
                        String ovrName = PipelineSpec.lensRelationName(spec.id, node.id) + "__ovr";
                        List<String> ovrId = List.of(quoted("lenses"), quoted(ovrName));
                        ObjectNode wrapper = compileOverrideWrapper(ovrId, targetRel, outOverrides, colDatatypes, mapper);
                        if (wrapper != null) {
                            relations.add(wrapper);
                            targetRel = ovrId;
                        }
                    } else {
                        // Case C: Push CASE WHEN / WHERE NOT (...) into OBDA source SQL for complex/multi-level/shared parents.
                        obdaOverrides = outOverrides;
                    }
                }
                relationByNode.put(node.id, targetRel);
                levelByNode.put(node.id, parentLevel);

                String classIri = node.config.path("targetClassIri").asText("").trim();
                String iriTemplate = node.config.path("iriTemplate").asText("").trim();
                if (!classIri.isEmpty() && !iriTemplate.isEmpty()) {
                    usedClasses.add(classIri);
                    appendObdaMapping(obdaMappings, spec.id, node.id, targetRel, classIri, iriTemplate, node.config, obdaOverrides, colDatatypes);
                    shapeCount += appendShaclShape(shapes, spec.id, node.id, classIri, node.config);
                }
            }
        }

        String lensesText = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
        StringBuilder obda = new StringBuilder();
        obda.append("[PrefixDeclaration]\n");
        obda.append("rdfs:\thttp://www.w3.org/2000/01/rdf-schema#\n");
        obda.append("xsd:\thttp://www.w3.org/2001/XMLSchema#\n");
        obda.append("owl:\thttp://www.w3.org/2002/07/owl#\n");
        obda.append("ex:\thttps://example.org/maintenance/\n\n");
        obda.append("[MappingDeclaration] @collection [[\n");
        obda.append(obdaMappings);
        obda.append("]]\n");

        return new CompileResult(
                root,
                lensesText,
                obda.toString(),
                shapeCount > 0 ? shapes.toString() : "",
                relationByNode,
                levelByNode,
                warnings);
    }

    private static ObjectNode compileBasicLens(List<String> lensId,
                                               PipelineSpec.PipelineNode parent,
                                               Map<String, List<String>> relationByNode,
                                               JsonNode config,
                                               ObjectMapper mapper) {
        ObjectNode lens = mapper.createObjectNode().put("type", "BasicLens");
        putStringArray(lens, "name", lensId);
        putStringArray(lens, "baseRelation", relationByNode.get(parent.id));
        putColumnsAddedAndHidden(lens, config, mapper);
        String filter = config.path("filterExpression").asText("").trim();
        if (!filter.isEmpty()) {
            lens.put("filterExpression", filter);
        }
        applyCommonConstraints(lens, config, mapper, true);
        return lens;
    }

    private static ObjectNode compileJoinLens(List<String> lensId,
                                              List<PipelineSpec.PipelineNode> inputs,
                                              Map<String, List<String>> relationByNode,
                                              JsonNode config,
                                              ObjectMapper mapper) {
        if (inputs.size() < 2) {
            throw new IllegalArgumentException("JoinLens requires at least two upstream SQL inputs.");
        }
        ObjectNode lens = mapper.createObjectNode().put("type", "JoinLens");
        putStringArray(lens, "name", lensId);
        ObjectNode join = lens.putObject("join");
        ArrayNode rels = join.putArray("relations");
        ArrayNode prefixes = join.putArray("columnPrefixes");
        JsonNode cfgPrefixes = config.path("columnPrefixes");
        for (int i = 0; i < inputs.size(); i++) {
            ArrayNode relArr = rels.addArray();
            for (String part : relationByNode.get(inputs.get(i).id)) {
                relArr.add(part);
            }
            String prefix = (cfgPrefixes.isArray() && i < cfgPrefixes.size() && !cfgPrefixes.get(i).asText("").isBlank())
                    ? cfgPrefixes.get(i).asText()
                    : "t" + (i + 1) + "_";
            prefixes.add(prefix);
        }
        putColumnsAddedAndHidden(lens, config, mapper);
        String filter = config.path("filterExpression").asText("").trim();
        if (!filter.isEmpty()) {
            lens.put("filterExpression", filter);
        }
        applyCommonConstraints(lens, config, mapper, true);
        return lens;
    }

    private static ObjectNode compileFlattenLens(List<String> lensId,
                                                 PipelineSpec.PipelineNode parent,
                                                 Map<String, List<String>> relationByNode,
                                                 JsonNode config,
                                                 ObjectMapper mapper) {
        JsonNode flat = config.path("flattenedColumn");
        String flatName = flat.path("name").asText("").trim();
        String flatType = flat.path("datatype").asText("json").trim();
        String newCol = config.path("newColumn").asText("").trim();
        if (flatName.isEmpty() || newCol.isEmpty()) {
            throw new IllegalArgumentException("FlattenLens requires flattenedColumn.name and newColumn.");
        }
        ObjectNode lens = mapper.createObjectNode().put("type", "FlattenLens");
        putStringArray(lens, "name", lensId);
        putStringArray(lens, "baseRelation", relationByNode.get(parent.id));
        lens.putObject("flattenedColumn")
                .put("name", flatName)
                .put("datatype", flatType);
        ObjectNode cols = lens.putObject("columns");
        ArrayNode kept = cols.putArray("kept");
        for (JsonNode k : config.path("keptColumns")) {
            if (k.isTextual() && !k.asText().isBlank()) kept.add(k.asText());
        }
        // Official Ontop JsonFlattenLens JSON property name is "new" (not "newColumn").
        cols.put("new", newCol);
        String pos = config.path("positionColumn").asText("").trim();
        if (!pos.isEmpty()) {
            cols.put("position", pos);
        }
        applyCommonConstraints(lens, config, mapper, true);
        return lens;
    }

    private static ObjectNode compileUnionLens(String pipelineId,
                                               String nodeId,
                                               List<String> lensId,
                                               List<PipelineSpec.PipelineNode> inputs,
                                               Map<String, List<String>> relationByNode,
                                               Map<String, Integer> levelByNode,
                                               ArrayNode relationsOut,
                                               JsonNode config,
                                               ObjectMapper mapper) {
        if (inputs.size() < 2) {
            throw new IllegalArgumentException("UnionLens requires at least two upstream SQL inputs.");
        }
        JsonNode alignedCols = config.path("alignedColumns");
        boolean emitBranchAligners = alignedCols.isArray() && alignedCols.size() > 0;
        ArrayNode unionRelations = mapper.createArrayNode();
        for (int i = 0; i < inputs.size(); i++) {
            PipelineSpec.PipelineNode input = inputs.get(i);
            List<String> branchRel = relationByNode.get(input.id);
            if (emitBranchAligners) {
                String alignName = PipelineSpec.lensRelationName(pipelineId, nodeId) + "__b" + i;
                List<String> alignId = List.of(quoted("lenses"), quoted(alignName));
                ObjectNode alignLens = mapper.createObjectNode().put("type", "BasicLens");
                putStringArray(alignLens, "name", alignId);
                putStringArray(alignLens, "baseRelation", branchRel);
                ObjectNode cols = alignLens.putObject("columns");
                ArrayNode added = cols.putArray("added");
                ArrayNode hidden = cols.putArray("hidden");
                for (JsonNode ac : alignedCols) {
                    String colName = ac.path("name").asText("").trim();
                    if (colName.isEmpty()) continue;
                    String castType = ac.path("castType").asText("").trim();
                    JsonNode branchExprs = ac.path("branchExpressions");
                    String expr = branchExprs.isObject() && branchExprs.has(input.id)
                            ? branchExprs.get(input.id).asText(colName)
                            : colName;
                    if (!castType.isEmpty()) {
                        expr = "CAST(" + expr + " AS " + castType + ")";
                    }
                    added.addObject().put("name", colName).put("expression", expr);
                }
                for (JsonNode h : config.path("hiddenColumns")) {
                    if (h.isTextual() && !h.asText().isBlank()) hidden.add(h.asText());
                }
                relationsOut.add(alignLens);
                branchRel = alignId;
                levelByNode.put(input.id + "__b" + i, levelByNode.getOrDefault(input.id, 0) + 1);
            }
            ArrayNode relArr = unionRelations.addArray();
            for (String part : branchRel) relArr.add(part);
        }
        ObjectNode lens = mapper.createObjectNode().put("type", "UnionLens");
        putStringArray(lens, "name", lensId);
        lens.set("unionRelations", unionRelations);
        lens.put("makeDistinct", config.path("makeDistinct").asBoolean(false));
        String provCol = config.path("provenanceColumn").asText("").trim();
        if (!provCol.isEmpty()) {
            lens.put("provenanceColumn", provCol);
        }
        applyCommonConstraints(lens, config, mapper, true);
        return lens;
    }

    private static ObjectNode compileSqlLens(List<String> lensId,
                                             JsonNode config,
                                             ObjectMapper mapper,
                                             List<String> warnings) {
        String sql = config.path("query").asText("").trim();
        if (sql.isEmpty()) {
            throw new IllegalArgumentException("SQLLens requires a non-empty query.");
        }
        ObjectNode lens = mapper.createObjectNode().put("type", "SQLLens");
        putStringArray(lens, "name", lensId);
        lens.put("query", sql);
        if (config.path("foreignKeys").isArray() && config.path("foreignKeys").size() > 0) {
            warnings.add("SQLLens ignores foreignKeys in Ontop 5; omitting foreignKeys from compiled JSON.");
        }
        // Intentionally pass includeForeignKeys = false for SQLLens.
        applyCommonConstraints(lens, config, mapper, false);
        return lens;
    }

    private static Map<String, String> extractColumnDatatypes(JsonNode config) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String arrayKey : new String[]{"propertyMappings", "shaclRules"}) {
            JsonNode arr = config.path(arrayKey);
            if (!arr.isArray()) continue;
            for (JsonNode item : arr) {
                String col = item.path("column").asText("").trim();
                String dt = item.path("datatype").asText("").trim();
                if (!col.isEmpty() && !dt.isEmpty()) {
                    map.put(col, dt);
                }
            }
        }
        return map;
    }

    private static void foldOverridesIntoBasicLens(ObjectNode lens,
                                                   List<OverrideRow> overrides,
                                                   Map<String, String> colDatatypes) {
        List<String> rejectPreds = new ArrayList<>();
        Map<String, List<String[]>> patchBranches = new LinkedHashMap<>();
        collectOverrideSql(overrides, colDatatypes, rejectPreds, patchBranches);
        if (rejectPreds.isEmpty() && patchBranches.isEmpty()) {
            return;
        }
        ObjectNode cols = lens.path("columns").isObject()
                ? (ObjectNode) lens.path("columns")
                : lens.putObject("columns");
        ArrayNode added = cols.path("added").isArray() ? (ArrayNode) cols.path("added") : cols.putArray("added");
        if (!cols.path("hidden").isArray()) {
            cols.putArray("hidden");
        }
        for (Map.Entry<String, List<String[]>> entry : patchBranches.entrySet()) {
            String col = entry.getKey();
            int existingIdx = -1;
            String baseExpr = col;
            for (int i = 0; i < added.size(); i++) {
                JsonNode existing = added.get(i);
                if (col.equals(existing.path("name").asText(""))) {
                    existingIdx = i;
                    String prior = existing.path("expression").asText("").trim();
                    if (!prior.isEmpty()) baseExpr = prior;
                    break;
                }
            }
            String caseExpr = buildCaseExpression(entry.getValue(), baseExpr);
            if (existingIdx >= 0) {
                ((ObjectNode) added.get(existingIdx)).put("expression", caseExpr);
            } else {
                added.addObject().put("name", col).put("expression", caseExpr);
            }
        }
        if (!rejectPreds.isEmpty()) {
            String existingFilter = lens.path("filterExpression").asText("").trim();
            String rejectClause = String.join(" AND ", rejectPreds);
            lens.put("filterExpression",
                    existingFilter.isEmpty() ? rejectClause : "(" + existingFilter + ") AND " + rejectClause);
        }
    }

    private static ObjectNode compileOverrideWrapper(List<String> wrapperId,
                                                     List<String> baseId,
                                                     List<OverrideRow> overrides,
                                                     Map<String, String> colDatatypes,
                                                     ObjectMapper mapper) {
        List<String> rejectPreds = new ArrayList<>();
        Map<String, List<String[]>> patchBranches = new LinkedHashMap<>();
        collectOverrideSql(overrides, colDatatypes, rejectPreds, patchBranches);
        if (rejectPreds.isEmpty() && patchBranches.isEmpty()) {
            return null;
        }
        ObjectNode lens = mapper.createObjectNode().put("type", "BasicLens");
        putStringArray(lens, "name", wrapperId);
        putStringArray(lens, "baseRelation", baseId);
        ObjectNode cols = lens.putObject("columns");
        ArrayNode added = cols.putArray("added");
        cols.putArray("hidden");
        for (Map.Entry<String, List<String[]>> entry : patchBranches.entrySet()) {
            String col = entry.getKey();
            added.addObject().put("name", col).put("expression", buildCaseExpression(entry.getValue(), col));
        }
        if (!rejectPreds.isEmpty()) {
            lens.put("filterExpression", String.join(" AND ", rejectPreds));
        }
        return lens;
    }

    private static void collectOverrideSql(List<OverrideRow> overrides,
                                           Map<String, String> colDatatypes,
                                           List<String> rejectPreds,
                                           Map<String, List<String[]>> patchBranches) {
        for (OverrideRow row : overrides) {
            if (row.keyValues.isEmpty()) continue;
            String pred = buildKeyPredicate(row.keyValues);
            if (row.rejected) {
                rejectPreds.add("NOT (" + pred + ")");
            } else {
                for (Map.Entry<String, String> patch : row.cellPatches.entrySet()) {
                    String dt = colDatatypes.getOrDefault(patch.getKey(), "");
                    patchBranches.computeIfAbsent(patch.getKey(), k -> new ArrayList<>())
                            .add(new String[]{pred, sqlPatchLiteral(patch.getValue(), dt)});
                }
            }
        }
    }

    private static String buildCaseExpression(List<String[]> branches, String fallbackExpr) {
        StringBuilder expr = new StringBuilder("CASE");
        for (String[] pair : branches) {
            expr.append(" WHEN ").append(pair[0]).append(" THEN ").append(pair[1]);
        }
        expr.append(" ELSE ").append(fallbackExpr).append(" END");
        return expr.toString();
    }

    private static void putColumnsAddedAndHidden(ObjectNode lens, JsonNode config, ObjectMapper mapper) {
        ObjectNode cols = lens.putObject("columns");
        ArrayNode added = cols.putArray("added");
        JsonNode cfgAdded = config.path("addedColumns");
        if (cfgAdded.isArray()) {
            for (JsonNode col : cfgAdded) {
                String name = col.path("name").asText("").trim();
                String expr = col.path("expression").asText("").trim();
                if (!name.isEmpty() && !expr.isEmpty()) {
                    added.addObject().put("name", name).put("expression", expr);
                }
            }
        }
        ArrayNode hidden = cols.putArray("hidden");
        JsonNode cfgHidden = config.path("hiddenColumns");
        if (cfgHidden.isArray()) {
            for (JsonNode h : cfgHidden) {
                if (h.isTextual() && !h.asText().isBlank()) {
                    hidden.add(h.asText());
                }
            }
        }
    }

    private static void applyCommonConstraints(ObjectNode lens, JsonNode config,
                                               ObjectMapper mapper, boolean includeForeignKeys) {
        JsonNode keys = config.path("keyColumns");
        JsonNode uks = config.path("uniqueKeys");
        ArrayNode ucAdded = mapper.createArrayNode();
        if (keys.isArray() && keys.size() > 0) {
            ArrayNode dets = mapper.createArrayNode();
            for (JsonNode k : keys) {
                if (k.isTextual() && !k.asText().isBlank()) dets.add(k.asText());
            }
            if (dets.size() > 0) {
                ObjectNode uc = ucAdded.addObject().put("name", "uc_key");
                uc.set("determinants", dets);
                uc.put("isPrimaryKey", false);
            }
        }
        if (uks.isArray()) {
            int idx = 1;
            for (JsonNode uk : uks) {
                if (uk.isArray() && uk.size() > 0) {
                    ArrayNode dets = mapper.createArrayNode();
                    for (JsonNode col : uk) {
                        if (col.isTextual() && !col.asText().isBlank()) dets.add(col.asText());
                    }
                    if (dets.size() > 0) {
                        ObjectNode uc = ucAdded.addObject().put("name", "uc_" + (idx++));
                        uc.set("determinants", dets);
                        uc.put("isPrimaryKey", false);
                    }
                }
            }
        }
        if (ucAdded.size() > 0) {
            lens.putObject("uniqueConstraints").set("added", ucAdded);
        }

        JsonNode nonNull = config.path("nonNullColumns");
        if (nonNull.isArray() && nonNull.size() > 0) {
            ArrayNode nnAdded = mapper.createArrayNode();
            for (JsonNode col : nonNull) {
                if (col.isTextual() && !col.asText().isBlank()) nnAdded.add(col.asText());
            }
            if (nnAdded.size() > 0) {
                lens.putObject("nonNullConstraints").set("added", nnAdded);
            }
        }

        JsonNode iriSafe = config.path("iriSafeColumns");
        if (iriSafe.isArray() && iriSafe.size() > 0) {
            ArrayNode isAdded = mapper.createArrayNode();
            for (JsonNode col : iriSafe) {
                if (col.isTextual() && !col.asText().isBlank()) isAdded.add(col.asText());
            }
            if (isAdded.size() > 0) {
                lens.putObject("iriSafeConstraints").set("added", isAdded);
            }
        }

        JsonNode fds = config.path("functionalDependencies");
        if (fds.isArray() && fds.size() > 0) {
            ArrayNode fdAdded = mapper.createArrayNode();
            for (JsonNode fd : fds) {
                if (fd.path("determinants").isArray() && fd.path("dependents").isArray()) {
                    ObjectNode entry = fdAdded.addObject();
                    entry.set("determinants", fd.path("determinants").deepCopy());
                    entry.set("dependents", fd.path("dependents").deepCopy());
                }
            }
            if (fdAdded.size() > 0) {
                lens.putObject("otherFunctionalDependencies").set("added", fdAdded);
            }
        }

        if (includeForeignKeys) {
            JsonNode fks = config.path("foreignKeys");
            if (fks.isArray() && fks.size() > 0) {
                ArrayNode fkAdded = mapper.createArrayNode();
                for (JsonNode fk : fks) {
                    if (fk.path("from").isArray() && fk.path("toRelation").isArray() && fk.path("toColumns").isArray()) {
                        ObjectNode entry = fkAdded.addObject()
                                .put("name", fk.path("name").asText("fk_ref"));
                        entry.set("from", fk.path("from").deepCopy());
                        ObjectNode to = entry.putObject("to");
                        to.set("relation", fk.path("toRelation").deepCopy());
                        to.set("columns", fk.path("toColumns").deepCopy());
                    }
                }
                if (fkAdded.size() > 0) {
                    lens.putObject("foreignKeys").set("added", fkAdded);
                }
            }
        }
    }

    private static void appendObdaMapping(StringBuilder out,
                                          String pipelineId,
                                          String nodeId,
                                          List<String> targetRel,
                                          String classIri,
                                          String iriTemplate,
                                          JsonNode config,
                                          List<OverrideRow> obdaOverrides,
                                          Map<String, String> colDatatypes) {
        String mappingId = PipelineSpec.lensRelationName(pipelineId, nodeId);
        Set<String> cols = new LinkedHashSet<>();
        extractTemplateVars(iriTemplate, cols);
        StringBuilder target = new StringBuilder();
        target.append("<").append(iriTemplate).append("> a <").append(classIri).append(">");
        JsonNode props = config.path("propertyMappings");
        if (props.isArray()) {
            for (JsonNode pm : props) {
                String col = pm.path("column").asText("").trim();
                String propIri = pm.path("propertyIri").asText("").trim();
                if (col.isEmpty() || propIri.isEmpty()) continue;
                cols.add(col);
                if (pm.path("isObjectProperty").asBoolean(false)) {
                    String objTpl = pm.path("targetIriTemplate").asText("{" + col + "}");
                    extractTemplateVars(objTpl, cols);
                    target.append(" ; <").append(propIri).append("> <").append(objTpl).append(">");
                } else {
                    String dt = pm.path("datatype").asText("").trim();
                    target.append(" ; <").append(propIri).append("> {").append(col).append("}");
                    if (!dt.isEmpty()) {
                        target.append("^^<").append(dt).append(">");
                    }
                }
            }
        }
        target.append(" .");
        List<String> rejectPreds = new ArrayList<>();
        Map<String, List<String[]>> patchBranches = new LinkedHashMap<>();
        if (obdaOverrides != null && !obdaOverrides.isEmpty()) {
            collectOverrideSql(obdaOverrides, colDatatypes, rejectPreds, patchBranches);
        }
        String selectCols;
        if (cols.isEmpty()) {
            selectCols = "*";
        } else {
            List<String> projected = new ArrayList<>(cols.size());
            for (String col : cols) {
                List<String[]> branches = patchBranches.get(col);
                if (branches != null && !branches.isEmpty()) {
                    projected.add(buildCaseExpression(branches, col) + " AS " + col);
                } else {
                    projected.add(col);
                }
            }
            selectCols = String.join(", ", projected);
        }
        String tableSql = String.join(".", targetRel);
        String whereSql = rejectPreds.isEmpty() ? "" : (" WHERE " + String.join(" AND ", rejectPreds));
        out.append("mappingId\t").append(mappingId).append("\n");
        out.append("target\t\t").append(target).append("\n");
        out.append("source\t\tSELECT ").append(selectCols).append(" FROM ").append(tableSql).append(whereSql).append("\n\n");
    }

    private static int appendShaclShape(StringBuilder out,
                                        String pipelineId,
                                        String nodeId,
                                        String classIri,
                                        JsonNode config) {
        JsonNode rules = config.path("shaclRules");
        if (!rules.isArray() || rules.size() == 0) {
            return 0;
        }
        String shapeIri = "https://example.org/dy-ontop/shape/" + PipelineSpec.lensRelationName(pipelineId, nodeId);
        out.append("<").append(shapeIri).append("> a sh:NodeShape ;\n");
        out.append("  sh:targetClass <").append(classIri).append("> ");
        for (JsonNode rule : rules) {
            String propIri = rule.path("propertyIri").asText("").trim();
            if (propIri.isEmpty()) {
                String col = rule.path("column").asText("").trim();
                if (col.isEmpty()) continue;
                propIri = "https://example.org/dy-ontop/prop/" + PipelineSpec.sqlSafeIdentifierPart(col);
            }
            out.append(";\n  sh:property [\n    sh:path <").append(propIri).append(">");
            if (rule.has("minCount") && rule.path("minCount").isIntegralNumber()) {
                out.append(" ;\n    sh:minCount ").append(rule.path("minCount").asInt());
            }
            if (!rule.path("datatype").asText("").isBlank()) {
                out.append(" ;\n    sh:datatype <").append(rule.path("datatype").asText().trim()).append(">");
            }
            if (rule.has("minInclusive") && rule.path("minInclusive").isNumber()) {
                out.append(" ;\n    sh:minInclusive ").append(rule.path("minInclusive").asText());
            }
            if (rule.has("maxInclusive") && rule.path("maxInclusive").isNumber()) {
                out.append(" ;\n    sh:maxInclusive ").append(rule.path("maxInclusive").asText());
            }
            if (!rule.path("pattern").asText("").isBlank()) {
                out.append(" ;\n    sh:pattern \"").append(escapeTurtle(rule.path("pattern").asText())).append("\"");
            }
            out.append("\n  ] ");
        }
        out.append(".\n\n");
        return 1;
    }

    private static void extractTemplateVars(String tpl, Set<String> cols) {
        int i = 0;
        while ((i = tpl.indexOf('{', i)) >= 0) {
            int end = tpl.indexOf('}', i + 1);
            if (end < 0) break;
            String col = tpl.substring(i + 1, end).trim();
            if (!col.isEmpty()) cols.add(col);
            i = end + 1;
        }
    }

    private static List<PipelineSpec.PipelineNode> sqlInputs(PipelineSpec spec, String nodeId) {
        List<PipelineSpec.PipelineNode> out = new ArrayList<>();
        for (PipelineSpec.PipelineNode in : spec.incomingNodes(nodeId)) {
            if ("sql-relation".equals(in.track)) out.add(in);
        }
        return out;
    }

    private static List<String> quoteRelation(List<String> parts) {
        List<String> out = new ArrayList<>(parts.size());
        for (String part : parts) {
            out.add(quoted(stripQuotes(part)));
        }
        return out;
    }

    public static String stripQuotes(String raw) {
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            return raw.substring(1, raw.length() - 1).replace("\"\"", "\"");
        }
        return raw;
    }

    public static String quoted(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static void putStringArray(ObjectNode target, String key, List<String> values) {
        ArrayNode arr = target.putArray(key);
        for (String v : values) arr.add(v);
    }

    private static String buildKeyPredicate(Map<String, String> keyValues) {
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, String> e : keyValues.entrySet()) {
            parts.add(e.getKey() + " = " + sqlLiteral(normalizeTimestampLiteral(e.getValue())));
        }
        return String.join(" AND ", parts);
    }

    private static String normalizeTimestampLiteral(String val) {
        if (val == null) return null;
        java.util.regex.Matcher m = ISO_NO_SECONDS.matcher(val.trim());
        if (m.matches()) {
            return m.group(1) + ":00" + m.group(2);
        }
        return val;
    }

    private static String sqlPatchLiteral(String val, String datatypeIri) {
        if (val == null) return "NULL";
        String trimmed = val.trim();
        String dt = datatypeIri == null ? "" : datatypeIri.trim();
        boolean isNumericType = dt.isEmpty()
                || dt.endsWith("#double") || dt.endsWith("#float") || dt.endsWith("#decimal")
                || dt.endsWith("#integer") || dt.endsWith("#int") || dt.endsWith("#long")
                || dt.endsWith("#short") || dt.endsWith("#byte");
        if (isNumericType && NUMERIC_LITERAL.matcher(trimmed).matches()) {
            return trimmed;
        }
        if (dt.endsWith("#boolean") && ("true".equalsIgnoreCase(trimmed) || "false".equalsIgnoreCase(trimmed))) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return sqlLiteral(val);
    }

    private static String sqlLiteral(String val) {
        if (val == null) return "NULL";
        return "'" + val.replace("'", "''") + "'";
    }

    private static String escapeTurtle(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
