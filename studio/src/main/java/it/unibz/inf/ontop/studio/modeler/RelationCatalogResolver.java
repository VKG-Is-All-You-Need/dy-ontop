package it.unibz.inf.ontop.studio.modeler;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;
import it.unibz.inf.ontop.studio.pipeline.OntopLensesCompilerVisitor;
import it.unibz.inf.ontop.studio.pipeline.PipelineSpec;
import it.unibz.inf.ontop.studio.pipeline.PipelineStore;
import it.unibz.inf.ontop.studio.source.DataSourceRegistry;
import it.unibz.inf.ontop.studio.source.SourceCatalog;
import it.unibz.inf.ontop.studio.source.SourceCredentials;
import it.unibz.inf.ontop.studio.source.SourceDescriptor;
import it.unibz.inf.ontop.studio.source.SourceKind;
import it.unibz.inf.ontop.studio.source.SourceManifestStore;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Unifies physical JDBC/DuckDB base tables and Phase 2 folded Ontop Lenses views
 * (`"lenses"."p_<pipelineId>__<nodeId>"`) into a single catalog for visual mapping forms & validation.
 */
public final class RelationCatalogResolver {
    private RelationCatalogResolver() {}

    public static final class ColumnInfo {
        public final String name;
        public final String typeName;
        public final String xsdHint;
        public final boolean nonNull;
        public final boolean key;

        ColumnInfo(String name, String typeName, String xsdHint, boolean nonNull, boolean key) {
            this.name = name;
            this.typeName = typeName == null ? "VARCHAR" : typeName;
            this.xsdHint = xsdHint == null ? "http://www.w3.org/2001/XMLSchema#string" : xsdHint;
            this.nonNull = nonNull;
            this.key = key;
        }
    }

    public static final class RelationEntry {
        public final String id; // qualified SQL reference (e.g. "lenses"."p_pipe__node" or "public"."orders")
        public final String label;
        public final String sourceType; // BASE_TABLE | ONTOP_LENS
        public final String lensType; // BasicLens | JoinLens | FlattenLens | UnionLens | SQLLens | ""
        public final String pipelineId;
        public final String nodeId;
        public final boolean preferredOverride;
        public final List<ColumnInfo> columns;
        public final List<String> keyColumns;
        public final List<String> nonNullColumns;
        public final List<String> iriSafeColumns;

        RelationEntry(String id, String label, String sourceType, String lensType,
                      String pipelineId, String nodeId, boolean preferredOverride,
                      List<ColumnInfo> columns, List<String> keyColumns,
                      List<String> nonNullColumns, List<String> iriSafeColumns) {
            this.id = id;
            this.label = label;
            this.sourceType = sourceType;
            this.lensType = lensType;
            this.pipelineId = pipelineId;
            this.nodeId = nodeId;
            this.preferredOverride = preferredOverride;
            this.columns = columns;
            this.keyColumns = keyColumns;
            this.nonNullColumns = nonNullColumns;
            this.iriSafeColumns = iriSafeColumns;
        }
    }

    public static final class Catalog {
        public final boolean jdbcAvailable;
        public final String jdbcNotice;
        public final List<RelationEntry> relations;

        Catalog(boolean jdbcAvailable, String jdbcNotice, List<RelationEntry> relations) {
            this.jdbcAvailable = jdbcAvailable;
            this.jdbcNotice = jdbcNotice;
            this.relations = relations;
        }

        public RelationEntry find(String sqlRelationRef) {
            if (sqlRelationRef == null || sqlRelationRef.isBlank()) return null;
            String normalized = normalizeSqlRelation(sqlRelationRef);
            for (RelationEntry entry : relations) {
                if (normalizeSqlRelation(entry.id).equals(normalized)) return entry;
            }
            // Fallback match on bare relation name
            for (RelationEntry entry : relations) {
                String bare = lastSegment(normalizeSqlRelation(entry.id));
                if (bare.equals(lastSegment(normalized))) return entry;
            }
            return null;
        }

        public ObjectNode toJson(ObjectMapper mapper) {
            ObjectNode out = mapper.createObjectNode()
                    .put("ok", true)
                    .put("jdbcAvailable", jdbcAvailable)
                    .put("jdbcNotice", jdbcNotice == null ? "" : jdbcNotice);
            ArrayNode relArr = out.putArray("relations");
            for (RelationEntry rel : relations) {
                ObjectNode r = relArr.addObject()
                        .put("id", rel.id)
                        .put("label", rel.label)
                        .put("sourceType", rel.sourceType)
                        .put("lensType", rel.lensType)
                        .put("pipelineId", rel.pipelineId)
                        .put("nodeId", rel.nodeId)
                        .put("preferredOverride", rel.preferredOverride);
                ArrayNode cols = r.putArray("columns");
                for (ColumnInfo c : rel.columns) {
                    cols.addObject()
                            .put("name", c.name)
                            .put("typeName", c.typeName)
                            .put("xsdHint", c.xsdHint)
                            .put("nonNull", c.nonNull)
                            .put("key", c.key);
                }
                ArrayNode keys = r.putArray("keyColumns");
                for (String k : rel.keyColumns) keys.add(k);
                ArrayNode nn = r.putArray("nonNullColumns");
                for (String n : rel.nonNullColumns) nn.add(n);
                ArrayNode is = r.putArray("iriSafeColumns");
                for (String s : rel.iriSafeColumns) is.add(s);
            }
            return out;
        }
    }

    public static Catalog resolve(Path projectRoot, ObjectNode draft, Path dataDir) {
        ObjectMapper mapper = StudioSourceSupport.json();
        List<RelationEntry> relations = new ArrayList<>();
        Map<String, List<ColumnInfo>> colsByNormalizedRel = new LinkedHashMap<>();
        boolean jdbcAvailable = false;
        String jdbcNotice = "";

        // 1. Discover physical JDBC / DuckDB base tables (degrade gracefully when offline).
        String jdbcText = draft == null ? "" : draft.path("documents").path("jdbc").asText("");
        Properties jdbc = StudioSourceSupport.parseJdbcProperties(jdbcText);
        String envPwd = System.getenv("DYONTOP_JDBC_PASSWORD");
        if (envPwd != null && !envPwd.isEmpty()) {
            jdbc.setProperty("jdbc.password", envPwd);
        }
        if (!jdbc.getProperty("jdbc.url", "").isBlank()) {
            try {
                ObjectNode listed = StudioSourceSupport.listJdbcTables(dataDir, jdbc);
                jdbcAvailable = true;
                for (JsonNode tbl : listed.path("tables")) {
                    String schema = tbl.path("schema").asText("");
                    String name = tbl.path("name").asText("");
                    String display = tbl.path("display").asText(name);
                    String qualified = schema.isBlank()
                            ? OntopLensesCompilerVisitor.quoted(name)
                            : OntopLensesCompilerVisitor.quoted(schema) + "." + OntopLensesCompilerVisitor.quoted(name);
                    ObjectNode detail = StudioSourceSupport.describeJdbcTable(dataDir, jdbc, display);
                    Set<String> pkSet = new LinkedHashSet<>();
                    for (JsonNode pk : detail.path("primaryKey")) {
                        if (pk.isTextual()) pkSet.add(pk.asText());
                    }
                    List<ColumnInfo> cols = new ArrayList<>();
                    for (JsonNode col : detail.path("columns")) {
                        String cname = col.path("name").asText("");
                        String tname = col.path("typeName").asText("VARCHAR");
                        cols.add(new ColumnInfo(cname, tname, xsdForSqlType(tname), pkSet.contains(cname), pkSet.contains(cname)));
                    }
                    RelationEntry entry = new RelationEntry(
                            qualified, display, "BASE_TABLE", "", "", "", false,
                            cols, new ArrayList<>(pkSet), new ArrayList<>(pkSet), List.of());
                    relations.add(entry);
                    colsByNormalizedRel.put(normalizeSqlRelation(qualified), cols);
                    colsByNormalizedRel.put(normalizeSqlRelation(name), cols);
                }
            } catch (Exception e) {
                jdbcNotice = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            }
        } else {
            jdbcNotice = "No JDBC connection configured; showing Ontop Lenses and offline schemas.";
        }

        // 2. Also index structured CSV/Parquet/JSONL schemas so Phase 2 Lenses over files resolve columns offline.
        try {
            DataSourceRegistry registry = DataSourceRegistry.createDefault(dataDir);
            for (SourceDescriptor sd : SourceManifestStore.listMerged(projectRoot, mapper)) {
                if (sd.kind() == SourceKind.DUCKDB_STRUCTURED) {
                    try {
                        SourceCatalog sc = registry.catalog(projectRoot, sd, SourceCredentials.empty());
                        List<ColumnInfo> cols = new ArrayList<>();
                        for (JsonNode item : sc.toJson(mapper).path("items")) {
                            String cname = item.path("columnName").asText("");
                            String tname = item.path("columnType").asText("VARCHAR");
                            double nullPct = item.path("nullPercentage").asDouble(0.0);
                            if (!cname.isEmpty()) {
                                cols.add(new ColumnInfo(cname, tname, xsdForSqlType(tname), nullPct == 0.0, false));
                            }
                        }
                        if (!cols.isEmpty()) {
                            colsByNormalizedRel.putIfAbsent(normalizeSqlRelation(sd.id()), cols);
                            colsByNormalizedRel.putIfAbsent(normalizeSqlRelation(sd.label()), cols);
                        }
                    } catch (Exception ignored) {
                        // Individual unreadable file must not block catalog resolution.
                    }
                }
            }
        } catch (Exception ignored) {
            // Gracefully skip source registry scan on failure.
        }

        // 3. Cross-reference Phase 2 pipelines for human labels and source-node schemas.
        Map<String, PipelineSpec.PipelineNode> nodeMetaByLensName = new LinkedHashMap<>();
        Map<String, String> pipelineNameById = new LinkedHashMap<>();
        Map<String, String> sourceTableByLensName = new LinkedHashMap<>();
        try {
            for (ObjectNode item : PipelineStore.list(projectRoot, mapper)) {
                String pid = item.path("id").asText("");
                if (pid.isEmpty()) continue;
                PipelineStore.LoadedPipeline loaded = PipelineStore.load(projectRoot, pid, mapper);
                pipelineNameById.put(pid, loaded.spec.name);
                for (PipelineSpec.PipelineNode node : loaded.spec.nodes) {
                    if (!"sql-relation".equals(node.track)) continue;
                    String lname = PipelineSpec.lensRelationName(pid, node.id);
                    nodeMetaByLensName.put(lname, node);
                    nodeMetaByLensName.put(lname + "__ovr", node);
                    // Map sourceId column schema to pipeline source node if structured
                    for (PipelineSpec.PipelineNode in : loaded.spec.incomingNodes(node.id)) {
                        if ("source".equals(in.kind)) {
                            String sid = in.config.path("sourceId").asText("");
                            String tbl = in.config.path("table").asText("");
                            if (!tbl.isEmpty()) sourceTableByLensName.put(lname, tbl);
                            else if (!sid.isEmpty()) sourceTableByLensName.put(lname, sid);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            // Pipeline metadata is optional enrichment.
        }

        // 4. Parse Phase 2 lenses.json (from draft documents or project-local lenses.json).
        String lensesText = draft == null ? "" : draft.path("documents").path("lenses").asText("");
        if (lensesText.isBlank()) {
            try {
                Path lensesFile = StudioSourceSupport.projectLocalFile(projectRoot, "lenses.json");
                if (Files.isRegularFile(lensesFile, LinkOption.NOFOLLOW_LINKS)) {
                    lensesText = new String(StudioSourceSupport.readProjectBytes(lensesFile, StudioSourceSupport.maxWorkspaceBytes()),
                            StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
                // Ignore unreadable lenses file.
            }
        }

        if (!lensesText.isBlank()) {
            try {
                JsonNode root = mapper.readTree(lensesText);
                JsonNode relArray = root.path("relations");
                if (relArray.isArray()) {
                    // Identify all raw lens names that have a companion __ovr override wrapper.
                    Set<String> lensNames = new LinkedHashSet<>();
                    for (JsonNode lens : relArray) {
                        lensNames.add(rawLensName(lens.path("name")));
                    }
                    Set<String> shadowedByOverride = new LinkedHashSet<>();
                    for (String n : lensNames) {
                        if (n.endsWith("__ovr")) {
                            shadowedByOverride.add(n.substring(0, n.length() - "__ovr".length()));
                        }
                    }
                    // Multi-pass resolve columns across stacked lenses
                    Map<String, JsonNode> lensByNorm = new LinkedHashMap<>();
                    for (JsonNode lens : relArray) {
                        lensByNorm.put(normalizeSqlRelation(joinName(lens.path("name"))), lens);
                    }
                    for (JsonNode lens : relArray) {
                        String rawName = rawLensName(lens.path("name"));
                        // Hide internal union branch aligners (__b0, __b1, ...)
                        if (rawName.matches(".*__b[0-9]+$")) continue;
                        // Prefer __ovr wrapper over its raw un-overridden parent
                        if (shadowedByOverride.contains(rawName)) continue;

                        String qualified = joinQuotedName(lens.path("name"));
                        String lensType = lens.path("type").asText("BasicLens");
                        boolean isOvr = rawName.endsWith("__ovr");
                        String baseLookupKey = isOvr ? rawName.substring(0, rawName.length() - "__ovr".length()) : rawName;
                        PipelineSpec.PipelineNode nodeMeta = nodeMetaByLensName.get(rawName);
                        if (nodeMeta == null) nodeMeta = nodeMetaByLensName.get(baseLookupKey);

                        String pid = "";
                        String nid = "";
                        if (rawName.startsWith("p_") && rawName.contains("__")) {
                            String body = rawName.substring(2);
                            if (isOvr) body = body.substring(0, body.length() - "__ovr".length());
                            int sep = body.indexOf("__");
                            if (sep > 0) {
                                pid = body.substring(0, sep);
                                nid = body.substring(sep + 2);
                            }
                        }

                        // Virtual unique/key determinants
                        Set<String> keys = new LinkedHashSet<>();
                        for (JsonNode uc : lens.path("uniqueConstraints").path("added")) {
                            for (JsonNode det : uc.path("determinants")) {
                                if (det.isTextual() && !det.asText().isBlank()) keys.add(det.asText());
                            }
                        }
                        if (keys.isEmpty() && nodeMeta != null) {
                            for (JsonNode k : nodeMeta.config.path("keyColumns")) {
                                if (k.isTextual() && !k.asText().isBlank()) keys.add(k.asText());
                            }
                        }
                        Set<String> nonNull = new LinkedHashSet<>();
                        for (JsonNode nn : lens.path("nonNullConstraints").path("added")) {
                            if (nn.isTextual() && !nn.asText().isBlank()) nonNull.add(nn.asText());
                        }
                        Set<String> iriSafe = new LinkedHashSet<>();
                        for (JsonNode is : lens.path("iriSafeConstraints").path("added")) {
                            if (is.isTextual() && !is.asText().isBlank()) iriSafe.add(is.asText());
                        }

                        List<ColumnInfo> resolvedCols = resolveLensColumns(
                                lens, lensByNorm, colsByNormalizedRel, sourceTableByLensName.get(baseLookupKey),
                                keys, nonNull, 0);
                        colsByNormalizedRel.put(normalizeSqlRelation(qualified), resolvedCols);

                        String label = nodeMeta != null
                                ? nodeMeta.label + (isOvr ? " (Override)" : "")
                                : (isOvr ? baseLookupKey + " (Override)" : rawName);
                        relations.add(new RelationEntry(
                                qualified, label, "ONTOP_LENS", lensType, pid, nid, isOvr,
                                resolvedCols, new ArrayList<>(keys), new ArrayList<>(nonNull), new ArrayList<>(iriSafe)));
                    }
                }
            } catch (Exception ignored) {
                // Invalid lenses.json draft will be reported by ModelerValidator.
            }
        }
        return new Catalog(jdbcAvailable, jdbcNotice, relations);
    }

    private static List<ColumnInfo> resolveLensColumns(JsonNode lens,
                                                       Map<String, JsonNode> lensByNorm,
                                                       Map<String, List<ColumnInfo>> colsByRel,
                                                       String fallbackSourceKey,
                                                       Set<String> keys,
                                                       Set<String> nonNull,
                                                       int depth) {
        if (depth > 8) return List.of();
        String type = lens.path("type").asText("BasicLens");
        Map<String, ColumnInfo> result = new LinkedHashMap<>();

        if ("BasicLens".equals(type)) {
            List<ColumnInfo> baseCols = lookupRelCols(lens.path("baseRelation"), lensByNorm, colsByRel, fallbackSourceKey, depth + 1);
            Set<String> hidden = readTextSet(lens.path("columns").path("hidden"));
            for (ColumnInfo c : baseCols) {
                if (!hidden.contains(c.name)) result.put(c.name, c);
            }
            for (JsonNode added : lens.path("columns").path("added")) {
                String name = added.path("name").asText("");
                if (!name.isEmpty()) {
                    ColumnInfo prior = result.get(name);
                    String typeName = prior != null ? prior.typeName : "VARCHAR";
                    result.put(name, new ColumnInfo(name, typeName, xsdForSqlType(typeName),
                            nonNull.contains(name) || (prior != null && prior.nonNull), keys.contains(name)));
                }
            }
        } else if ("JoinLens".equals(type)) {
            JsonNode rels = lens.path("join").path("relations");
            JsonNode prefixes = lens.path("join").path("columnPrefixes");
            Set<String> hidden = readTextSet(lens.path("columns").path("hidden"));
            for (int i = 0; i < rels.size(); i++) {
                String pfx = prefixes.isArray() && i < prefixes.size() ? prefixes.get(i).asText("") : "";
                List<ColumnInfo> partCols = lookupRelCols(rels.get(i), lensByNorm, colsByRel, null, depth + 1);
                for (ColumnInfo c : partCols) {
                    String nextName = pfx + c.name;
                    if (!hidden.contains(nextName)) {
                        result.put(nextName, new ColumnInfo(nextName, c.typeName, c.xsdHint,
                                nonNull.contains(nextName) || c.nonNull, keys.contains(nextName)));
                    }
                }
            }
            for (JsonNode added : lens.path("columns").path("added")) {
                String name = added.path("name").asText("");
                if (!name.isEmpty()) {
                    result.put(name, new ColumnInfo(name, "VARCHAR", xsdForSqlType("VARCHAR"),
                            nonNull.contains(name), keys.contains(name)));
                }
            }
        } else if ("FlattenLens".equals(type)) {
            List<ColumnInfo> baseCols = lookupRelCols(lens.path("baseRelation"), lensByNorm, colsByRel, fallbackSourceKey, depth + 1);
            Map<String, ColumnInfo> baseMap = new LinkedHashMap<>();
            for (ColumnInfo c : baseCols) baseMap.put(c.name, c);
            for (JsonNode kept : lens.path("columns").path("kept")) {
                String name = kept.asText("");
                if (!name.isEmpty()) {
                    ColumnInfo orig = baseMap.get(name);
                    String tname = orig != null ? orig.typeName : "VARCHAR";
                    result.put(name, new ColumnInfo(name, tname, xsdForSqlType(tname),
                            nonNull.contains(name), keys.contains(name)));
                }
            }
            String newCol = lens.path("columns").path("new").asText("");
            if (!newCol.isEmpty()) {
                result.put(newCol, new ColumnInfo(newCol, "VARCHAR", xsdForSqlType("VARCHAR"),
                        nonNull.contains(newCol), keys.contains(newCol)));
            }
            String posCol = lens.path("columns").path("position").asText("");
            if (!posCol.isEmpty()) {
                result.put(posCol, new ColumnInfo(posCol, "INTEGER", xsdForSqlType("INTEGER"),
                        nonNull.contains(posCol), keys.contains(posCol)));
            }
        } else if ("UnionLens".equals(type)) {
            JsonNode branches = lens.path("unionRelations");
            if (branches.isArray() && branches.size() > 0) {
                for (ColumnInfo c : lookupRelCols(branches.get(0), lensByNorm, colsByRel, null, depth + 1)) {
                    result.put(c.name, c);
                }
            }
            String prov = lens.path("provenanceColumn").asText("");
            if (!prov.isEmpty()) {
                result.put(prov, new ColumnInfo(prov, "VARCHAR", xsdForSqlType("VARCHAR"), true, false));
            }
        } else if ("SQLLens".equals(type)) {
            for (String col : ObdaDocumentCodec.extractSelectColumns(lens.path("query").asText(""))) {
                result.put(col, new ColumnInfo(col, "VARCHAR", xsdForSqlType("VARCHAR"),
                        nonNull.contains(col), keys.contains(col)));
            }
        }

        // Ensure key/nonNull/iriSafe columns always appear even when offline base metadata is unavailable
        for (String col : keys) {
            result.putIfAbsent(col, new ColumnInfo(col, "VARCHAR", xsdForSqlType("VARCHAR"), true, true));
        }
        for (String col : nonNull) {
            result.putIfAbsent(col, new ColumnInfo(col, "VARCHAR", xsdForSqlType("VARCHAR"), true, keys.contains(col)));
        }

        // Refresh key/nonNull flags
        List<ColumnInfo> finalCols = new ArrayList<>(result.size());
        for (ColumnInfo c : result.values()) {
            boolean isKey = keys.contains(c.name) || c.key;
            boolean isNn = nonNull.contains(c.name) || c.nonNull;
            finalCols.add(new ColumnInfo(c.name, c.typeName, c.xsdHint, isNn, isKey));
        }
        return finalCols;
    }

    private static List<ColumnInfo> lookupRelCols(JsonNode nameArr,
                                                  Map<String, JsonNode> lensByNorm,
                                                  Map<String, List<ColumnInfo>> colsByRel,
                                                  String fallbackSourceKey,
                                                  int depth) {
        String key = normalizeSqlRelation(joinName(nameArr));
        if (colsByRel.containsKey(key)) return colsByRel.get(key);
        String bare = lastSegment(key);
        if (colsByRel.containsKey(bare)) return colsByRel.get(bare);
        if (lensByNorm.containsKey(key)) {
            return resolveLensColumns(lensByNorm.get(key), lensByNorm, colsByRel, fallbackSourceKey,
                    Set.of(), Set.of(), depth);
        }
        if (fallbackSourceKey != null && colsByRel.containsKey(normalizeSqlRelation(fallbackSourceKey))) {
            return colsByRel.get(normalizeSqlRelation(fallbackSourceKey));
        }
        return List.of();
    }

    private static Set<String> readTextSet(JsonNode arr) {
        Set<String> out = new LinkedHashSet<>();
        if (arr.isArray()) {
            for (JsonNode n : arr) {
                if (n.isTextual() && !n.asText().isBlank()) out.add(n.asText());
            }
        }
        return out;
    }

    private static String joinName(JsonNode arr) {
        List<String> parts = new ArrayList<>();
        if (arr.isArray()) {
            for (JsonNode p : arr) parts.add(OntopLensesCompilerVisitor.stripQuotes(p.asText("")));
        }
        return String.join(".", parts);
    }

    private static String joinQuotedName(JsonNode arr) {
        List<String> parts = new ArrayList<>();
        if (arr.isArray()) {
            for (JsonNode p : arr) parts.add(OntopLensesCompilerVisitor.quoted(OntopLensesCompilerVisitor.stripQuotes(p.asText(""))));
        }
        return String.join(".", parts);
    }

    private static String rawLensName(JsonNode arr) {
        if (arr.isArray() && arr.size() > 0) {
            return OntopLensesCompilerVisitor.stripQuotes(arr.get(arr.size() - 1).asText(""));
        }
        return "";
    }

    public static String normalizeSqlRelation(String raw) {
        if (raw == null) return "";
        return raw.replace("\"", "").replace("`", "").strip().toLowerCase(Locale.ROOT);
    }

    private static String lastSegment(String normalized) {
        int dot = normalized.lastIndexOf('.');
        return dot >= 0 ? normalized.substring(dot + 1) : normalized;
    }

    public static String xsdForSqlType(String sqlType) {
        String upper = sqlType == null ? "" : sqlType.toUpperCase(Locale.ROOT);
        if (upper.contains("DOUBLE") || upper.contains("FLOAT") || upper.contains("REAL")) {
            return "http://www.w3.org/2001/XMLSchema#double";
        }
        if (upper.contains("DECIMAL") || upper.contains("NUMERIC")) {
            return "http://www.w3.org/2001/XMLSchema#decimal";
        }
        if (upper.contains("INT")) {
            return "http://www.w3.org/2001/XMLSchema#integer";
        }
        if (upper.contains("BOOL")) {
            return "http://www.w3.org/2001/XMLSchema#boolean";
        }
        if (upper.contains("TIMESTAMP")) {
            return "http://www.w3.org/2001/XMLSchema#dateTime";
        }
        if (upper.contains("DATE")) {
            return "http://www.w3.org/2001/XMLSchema#date";
        }
        return "http://www.w3.org/2001/XMLSchema#string";
    }
}
