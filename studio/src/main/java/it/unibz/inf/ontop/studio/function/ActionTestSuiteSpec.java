package it.unibz.inf.ontop.studio.function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import it.unibz.inf.ontop.studio.StudioSourceSupport;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Declarative boundary test-suite specification (schemaVersion: 1) executed inside an in-memory DuckDB sandbox. */
public final class ActionTestSuiteSpec {
    public static final int SCHEMA_VERSION = 1;
    private static final Pattern SAFE_IDENT = Pattern.compile("[a-z_][a-z_0-9]{0,62}");
    private static final Pattern SAFE_TABLE = Pattern.compile("[a-z_][a-z_0-9]{0,62}(?:\\.[a-z_][a-z_0-9]{0,62})?");
    private static final Pattern SAFE_SQL_TYPE = Pattern.compile(
            "(?i)(?:VARCHAR(?:\\(\\d{1,4}\\))?|TEXT|INTEGER|INT|BIGINT|DOUBLE|FLOAT|BOOLEAN|BOOL|DATE|TIMESTAMPTZ|TIMESTAMP(?:\\s+WITH\\s+TIME\\s+ZONE)?|DECIMAL(?:\\(\\d{1,2}(?:\\s*,\\s*\\d{1,2})?\\))?|NUMERIC(?:\\(\\d{1,2}(?:\\s*,\\s*\\d{1,2})?\\))?)");
    private static final Pattern SAFE_NUM = Pattern.compile("-?[0-9]+(?:\\.[0-9]+)?");

    public enum ExpectedOutcome {
        HAPPY_PATH,
        FUNCTION_GUARD_REJECT,
        SPARQL_GUARD_REJECT,
        NULL_ORIGINAL_MATCH,
        CONCURRENT_MODIFICATION_CONFLICT,
        SHACL_VIOLATION
    }

    public static final class FixtureColumn {
        public final String name;
        public final String sqlType;
        public final boolean primaryKey;

        public FixtureColumn(String name, String sqlType, boolean primaryKey) {
            String cleanName = (name == null ? "" : name).trim().toLowerCase(Locale.ROOT);
            if (!SAFE_IDENT.matcher(cleanName).matches()) {
                throw new IllegalArgumentException("Invalid fixture column identifier: " + name);
            }
            String cleanType = (sqlType == null || sqlType.isBlank() ? "VARCHAR" : sqlType.trim());
            if (!SAFE_SQL_TYPE.matcher(cleanType).matches()) {
                throw new IllegalArgumentException("Unsupported fixture column SQL type: " + sqlType);
            }
            this.name = cleanName;
            this.sqlType = cleanType;
            this.primaryKey = primaryKey;
        }
    }

    public static final class TestCaseSpec {
        public final String id;
        public final String label;
        public final String targetIri;
        public final String tenantId;
        public final String actorId;
        public final List<String> roles;
        public final Map<String, String> inputs; // paramName -> lexical value
        public final Map<String, String> inputDatatypes; // paramName -> XSD datatype IRI (optional)
        public final List<String> seedSql;
        public final List<Map<String, String>> seedRows; // null value -> SQL NULL
        public final String concurrentMutationSql;
        public final Map<String, String> concurrentRowPatch; // column -> new value (null -> SQL NULL)
        public final ExpectedOutcome expectedOutcome;
        public final String expectedViolationCode;
        public final List<String> expectedConflictColumns;

        public TestCaseSpec(String id, String label, String targetIri, String tenantId, String actorId,
                            List<String> roles, Map<String, String> inputs, Map<String, String> inputDatatypes,
                            List<String> seedSql, String concurrentMutationSql, ExpectedOutcome expectedOutcome,
                            String expectedViolationCode, List<String> expectedConflictColumns) {
            this(id, label, targetIri, tenantId, actorId, roles, inputs, inputDatatypes,
                    seedSql, List.of(), concurrentMutationSql, Map.of(),
                    expectedOutcome, expectedViolationCode, expectedConflictColumns);
        }

        public TestCaseSpec(String id, String label, String targetIri, String tenantId, String actorId,
                            List<String> roles, Map<String, String> inputs, Map<String, String> inputDatatypes,
                            List<String> seedSql, List<Map<String, String>> seedRows,
                            String concurrentMutationSql, Map<String, String> concurrentRowPatch,
                            ExpectedOutcome expectedOutcome,
                            String expectedViolationCode, List<String> expectedConflictColumns) {
            this.id = id;
            this.label = label == null || label.isBlank() ? id : label;
            this.targetIri = targetIri;
            this.tenantId = tenantId == null || tenantId.isBlank() ? "north" : tenantId;
            this.actorId = actorId == null || actorId.isBlank() ? "sandbox-tester" : actorId;
            this.roles = roles == null ? List.of() : List.copyOf(roles);
            this.inputs = inputs == null ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(inputs));
            this.inputDatatypes = inputDatatypes == null
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(inputDatatypes));
            this.seedSql = seedSql == null ? List.of() : List.copyOf(seedSql);
            List<Map<String, String>> rowsCopy = new ArrayList<>();
            if (seedRows != null) {
                for (Map<String, String> row : seedRows) {
                    if (row != null) rowsCopy.add(Collections.unmodifiableMap(new LinkedHashMap<>(row)));
                }
            }
            this.seedRows = Collections.unmodifiableList(rowsCopy);
            this.concurrentMutationSql = concurrentMutationSql == null ? "" : concurrentMutationSql;
            this.concurrentRowPatch = concurrentRowPatch == null
                    ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(concurrentRowPatch));
            this.expectedOutcome = expectedOutcome;
            this.expectedViolationCode = expectedViolationCode == null ? "" : expectedViolationCode;
            this.expectedConflictColumns = expectedConflictColumns == null
                    ? List.of() : List.copyOf(expectedConflictColumns);
        }
    }

    public final String id;
    public final String actionIri;
    public final String actionVersion;
    public final String dataSource;
    public final String targetTable;
    public final List<FixtureColumn> fixtureColumns;
    public final List<String> fixtureSchemaSql;
    public final List<TestCaseSpec> cases;

    public ActionTestSuiteSpec(String id, String actionIri, String actionVersion, String dataSource,
                               List<String> fixtureSchemaSql, List<TestCaseSpec> cases) {
        this(id, actionIri, actionVersion, dataSource, "", List.of(), fixtureSchemaSql, cases);
    }

    public ActionTestSuiteSpec(String id, String actionIri, String actionVersion, String dataSource,
                               String targetTable, List<FixtureColumn> fixtureColumns,
                               List<String> fixtureSchemaSql, List<TestCaseSpec> cases) {
        this.id = id;
        this.actionIri = actionIri;
        this.actionVersion = actionVersion;
        this.dataSource = dataSource;
        String cleanTable = (targetTable == null ? "" : targetTable).trim().toLowerCase(Locale.ROOT);
        if (!cleanTable.isEmpty() && !SAFE_TABLE.matcher(cleanTable).matches()) {
            throw new IllegalArgumentException("Invalid targetTable identifier: " + targetTable);
        }
        this.targetTable = cleanTable;
        this.fixtureColumns = fixtureColumns == null ? List.of() : List.copyOf(fixtureColumns);
        this.fixtureSchemaSql = fixtureSchemaSql == null ? List.of() : List.copyOf(fixtureSchemaSql);
        this.cases = cases == null ? List.of() : List.copyOf(cases);
    }

    public List<String> effectiveFixtureSchemaSql() {
        if (!fixtureSchemaSql.isEmpty()) return fixtureSchemaSql;
        if (targetTable.isEmpty() || fixtureColumns.isEmpty()) return List.of();
        List<String> ddl = new ArrayList<>();
        int dot = targetTable.indexOf('.');
        if (dot > 0) {
            ddl.add("CREATE SCHEMA IF NOT EXISTS " + targetTable.substring(0, dot));
        }
        ddl.add("DROP TABLE IF EXISTS " + targetTable);
        List<String> defs = new ArrayList<>();
        List<String> pks = new ArrayList<>();
        for (FixtureColumn col : fixtureColumns) {
            defs.add(col.name + " " + col.sqlType);
            if (col.primaryKey) pks.add(col.name);
        }
        if (!pks.isEmpty()) {
            defs.add("PRIMARY KEY (" + String.join(", ", pks) + ")");
        }
        ddl.add("CREATE TABLE " + targetTable + " (" + String.join(", ", defs) + ")");
        return ddl;
    }

    public List<String> effectiveSeedSql(TestCaseSpec tc) {
        if (!tc.seedSql.isEmpty()) return tc.seedSql;
        if (targetTable.isEmpty() || fixtureColumns.isEmpty() || tc.seedRows.isEmpty()) return List.of();
        Map<String, FixtureColumn> colByName = columnMap();
        List<String> out = new ArrayList<>();
        for (Map<String, String> row : tc.seedRows) {
            List<String> cols = new ArrayList<>();
            List<String> vals = new ArrayList<>();
            for (FixtureColumn col : fixtureColumns) {
                if (!row.containsKey(col.name)) continue;
                cols.add(col.name);
                vals.add(toSqlLiteral(row.get(col.name), col.sqlType));
            }
            for (Map.Entry<String, String> e : row.entrySet()) {
                String k = e.getKey().trim().toLowerCase(Locale.ROOT);
                if (colByName.containsKey(k) || !SAFE_IDENT.matcher(k).matches()) continue;
                cols.add(k);
                vals.add(toSqlLiteral(e.getValue(), "VARCHAR"));
            }
            if (!cols.isEmpty()) {
                out.add("INSERT INTO " + targetTable + " (" + String.join(", ", cols)
                        + ") VALUES (" + String.join(", ", vals) + ")");
            }
        }
        return out;
    }

    public String effectiveConcurrentMutationSql(TestCaseSpec tc) {
        if (tc.concurrentMutationSql != null && !tc.concurrentMutationSql.isBlank()) {
            return tc.concurrentMutationSql;
        }
        if (targetTable.isEmpty() || tc.concurrentRowPatch.isEmpty()) return "";
        Map<String, FixtureColumn> colByName = columnMap();
        List<String> sets = new ArrayList<>();
        for (Map.Entry<String, String> e : tc.concurrentRowPatch.entrySet()) {
            String colName = e.getKey().trim().toLowerCase(Locale.ROOT);
            if (!SAFE_IDENT.matcher(colName).matches()) {
                throw new IllegalArgumentException("Invalid column in concurrentRowPatch: " + e.getKey());
            }
            FixtureColumn meta = colByName.get(colName);
            sets.add(colName + " = " + toSqlLiteral(e.getValue(), meta == null ? "VARCHAR" : meta.sqlType));
        }
        if (sets.isEmpty()) return "";
        List<String> whereParts = new ArrayList<>();
        if (!tc.seedRows.isEmpty()) {
            Map<String, String> firstRow = tc.seedRows.get(0);
            for (FixtureColumn col : fixtureColumns) {
                if (col.primaryKey && firstRow.containsKey(col.name)) {
                    String v = firstRow.get(col.name);
                    whereParts.add(v == null ? (col.name + " IS NULL")
                            : (col.name + " = " + toSqlLiteral(v, col.sqlType)));
                }
            }
        }
        if (whereParts.isEmpty() && colByName.containsKey("tenant_id")) {
            whereParts.add("tenant_id = " + toSqlLiteral(tc.tenantId, "VARCHAR"));
        }
        return "UPDATE " + targetTable + " SET " + String.join(", ", sets)
                + (whereParts.isEmpty() ? "" : " WHERE " + String.join(" AND ", whereParts));
    }

    private Map<String, FixtureColumn> columnMap() {
        Map<String, FixtureColumn> map = new LinkedHashMap<>();
        for (FixtureColumn c : fixtureColumns) map.put(c.name, c);
        return map;
    }

    private static String toSqlLiteral(String raw, String sqlType) {
        if (raw == null) return "NULL";
        String upper = sqlType == null ? "VARCHAR" : sqlType.toUpperCase(Locale.ROOT);
        if ((upper.startsWith("INT") || upper.startsWith("BIGINT") || upper.startsWith("DECIMAL")
                || upper.startsWith("NUMERIC") || upper.startsWith("DOUBLE") || upper.startsWith("FLOAT"))
                && SAFE_NUM.matcher(raw.trim()).matches()) {
            return raw.trim();
        }
        if (upper.startsWith("BOOL")) {
            if ("true".equalsIgnoreCase(raw.trim())) return "TRUE";
            if ("false".equalsIgnoreCase(raw.trim())) return "FALSE";
        }
        return "'" + raw.replace("'", "''") + "'";
    }

    public static ActionTestSuiteSpec parse(String jsonText) throws IOException {
        JsonNode root = StudioSourceSupport.json().readTree(jsonText);
        if (root == null || !root.isObject() || root.path("schemaVersion").asInt() != SCHEMA_VERSION) {
            throw new IllegalArgumentException("Action test suite requires schemaVersion 1.");
        }
        String id = requiredText(root, "id");
        String actionIri = requiredText(root, "actionIri");
        String actionVersion = root.path("actionVersion").asText("1.0.0");
        String dataSource = root.path("dataSource").asText("orders");
        String targetTable = root.path("targetTable").asText("");
        List<FixtureColumn> fixtureCols = new ArrayList<>();
        if (root.path("fixtureColumns").isArray()) {
            for (JsonNode col : root.path("fixtureColumns")) {
                if (!col.isObject()) continue;
                fixtureCols.add(new FixtureColumn(
                        col.path("name").asText(""),
                        col.path("sqlType").asText("VARCHAR"),
                        col.path("primaryKey").asBoolean(false)));
            }
        }
        List<String> schemaSql = stringList(root.path("fixtureSchemaSql"));
        List<TestCaseSpec> cases = new ArrayList<>();
        for (JsonNode item : root.path("cases")) {
            String cid = requiredText(item, "id");
            String label = item.path("label").asText(cid);
            String targetIri = requiredText(item, "targetIri");
            String tenantId = item.path("tenantId").asText("north");
            String actorId = item.path("actorId").asText("sandbox-tester");
            List<String> roles = stringList(item.path("roles"));
            Map<String, String> inputs = stringMap(item.path("inputs"));
            Map<String, String> inputTypes = stringMap(item.path("inputDatatypes"));
            List<String> seedSql = stringList(item.path("seedSql"));
            List<Map<String, String>> seedRows = new ArrayList<>();
            if (item.path("seedRows").isArray()) {
                for (JsonNode r : item.path("seedRows")) {
                    if (r.isObject()) seedRows.add(nullableStringMap(r));
                }
            }
            String concurrentSql = item.path("concurrentMutationSql").asText("");
            Map<String, String> concurrentPatch = item.path("concurrentRowPatch").isObject()
                    ? nullableStringMap(item.path("concurrentRowPatch")) : Map.of();
            ExpectedOutcome expected = ExpectedOutcome.valueOf(requiredText(item, "expectedOutcome"));
            String violationCode = item.path("expectedViolationCode").asText("");
            List<String> conflictCols = stringList(item.path("expectedConflictColumns"));
            cases.add(new TestCaseSpec(cid, label, targetIri, tenantId, actorId, roles, inputs, inputTypes,
                    seedSql, seedRows, concurrentSql, concurrentPatch, expected, violationCode, conflictCols));
        }
        return new ActionTestSuiteSpec(id, actionIri, actionVersion, dataSource, targetTable, fixtureCols, schemaSql, cases);
    }

    public ObjectNode toJson() {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode root = mapper.createObjectNode()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("id", id)
                .put("actionIri", actionIri)
                .put("actionVersion", actionVersion)
                .put("dataSource", dataSource)
                .put("targetTable", targetTable);
        ArrayNode colsArr = root.putArray("fixtureColumns");
        for (FixtureColumn col : fixtureColumns) {
            colsArr.addObject()
                    .put("name", col.name)
                    .put("sqlType", col.sqlType)
                    .put("primaryKey", col.primaryKey);
        }
        ArrayNode schema = root.putArray("fixtureSchemaSql");
        fixtureSchemaSql.forEach(schema::add);
        ArrayNode casesArr = root.putArray("cases");
        for (TestCaseSpec tc : cases) {
            ObjectNode c = casesArr.addObject()
                    .put("id", tc.id)
                    .put("label", tc.label)
                    .put("targetIri", tc.targetIri)
                    .put("tenantId", tc.tenantId)
                    .put("actorId", tc.actorId)
                    .put("concurrentMutationSql", tc.concurrentMutationSql)
                    .put("expectedOutcome", tc.expectedOutcome.name())
                    .put("expectedViolationCode", tc.expectedViolationCode);
            ArrayNode rolesArr = c.putArray("roles");
            tc.roles.forEach(rolesArr::add);
            ObjectNode inputsNode = c.putObject("inputs");
            tc.inputs.forEach(inputsNode::put);
            ObjectNode dtNode = c.putObject("inputDatatypes");
            tc.inputDatatypes.forEach(dtNode::put);
            ArrayNode seedArr = c.putArray("seedSql");
            tc.seedSql.forEach(seedArr::add);
            ArrayNode rowsArr = c.putArray("seedRows");
            for (Map<String, String> row : tc.seedRows) {
                ObjectNode rn = rowsArr.addObject();
                row.forEach((k, v) -> {
                    if (v == null) rn.putNull(k);
                    else rn.put(k, v);
                });
            }
            ObjectNode patchNode = c.putObject("concurrentRowPatch");
            tc.concurrentRowPatch.forEach((k, v) -> {
                if (v == null) patchNode.putNull(k);
                else patchNode.put(k, v);
            });
            ArrayNode ccArr = c.putArray("expectedConflictColumns");
            tc.expectedConflictColumns.forEach(ccArr::add);
        }
        return root;
    }

    public String toJsonString() throws IOException {
        return StudioSourceSupport.json().writerWithDefaultPrettyPrinter().writeValueAsString(toJson()) + "\n";
    }

    private static String requiredText(JsonNode node, String field) {
        String v = node.path(field).asText("").strip();
        if (v.isEmpty()) {
            throw new IllegalArgumentException("Missing required test suite field: " + field);
        }
        return v;
    }

    private static List<String> stringList(JsonNode node) {
        List<String> out = new ArrayList<>();
        if (node != null && node.isArray()) {
            for (JsonNode el : node) {
                if (el.isTextual()) out.add(el.textValue());
            }
        }
        return out;
    }

    private static Map<String, String> stringMap(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            var it = node.fields();
            while (it.hasNext()) {
                var e = it.next();
                if (!e.getValue().isNull()) {
                    out.put(e.getKey(), e.getValue().asText());
                }
            }
        }
        return out;
    }

    private static Map<String, String> nullableStringMap(JsonNode node) {
        Map<String, String> out = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            var it = node.fields();
            while (it.hasNext()) {
                var e = it.next();
                out.put(e.getKey(), e.getValue().isNull() ? null : e.getValue().asText());
            }
        }
        return out;
    }
}
