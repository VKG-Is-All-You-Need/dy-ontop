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
import java.util.Map;

/** Declarative boundary test-suite specification (schemaVersion: 1) executed inside an in-memory DuckDB sandbox. */
public final class ActionTestSuiteSpec {
    public static final int SCHEMA_VERSION = 1;

    public enum ExpectedOutcome {
        HAPPY_PATH,
        FUNCTION_GUARD_REJECT,
        SPARQL_GUARD_REJECT,
        NULL_ORIGINAL_MATCH,
        CONCURRENT_MODIFICATION_CONFLICT,
        SHACL_VIOLATION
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
        public final String concurrentMutationSql;
        public final ExpectedOutcome expectedOutcome;
        public final String expectedViolationCode;
        public final List<String> expectedConflictColumns;

        public TestCaseSpec(String id, String label, String targetIri, String tenantId, String actorId,
                            List<String> roles, Map<String, String> inputs, Map<String, String> inputDatatypes,
                            List<String> seedSql, String concurrentMutationSql, ExpectedOutcome expectedOutcome,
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
            this.concurrentMutationSql = concurrentMutationSql == null ? "" : concurrentMutationSql;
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
    public final List<String> fixtureSchemaSql;
    public final List<TestCaseSpec> cases;

    public ActionTestSuiteSpec(String id, String actionIri, String actionVersion, String dataSource,
                               List<String> fixtureSchemaSql, List<TestCaseSpec> cases) {
        this.id = id;
        this.actionIri = actionIri;
        this.actionVersion = actionVersion;
        this.dataSource = dataSource;
        this.fixtureSchemaSql = fixtureSchemaSql == null ? List.of() : List.copyOf(fixtureSchemaSql);
        this.cases = cases == null ? List.of() : List.copyOf(cases);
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
            String concurrentSql = item.path("concurrentMutationSql").asText("");
            ExpectedOutcome expected = ExpectedOutcome.valueOf(requiredText(item, "expectedOutcome"));
            String violationCode = item.path("expectedViolationCode").asText("");
            List<String> conflictCols = stringList(item.path("expectedConflictColumns"));
            cases.add(new TestCaseSpec(cid, label, targetIri, tenantId, actorId, roles, inputs, inputTypes,
                    seedSql, concurrentSql, expected, violationCode, conflictCols));
        }
        return new ActionTestSuiteSpec(id, actionIri, actionVersion, dataSource, schemaSql, cases);
    }

    public ObjectNode toJson() {
        ObjectMapper mapper = StudioSourceSupport.json();
        ObjectNode root = mapper.createObjectNode()
                .put("schemaVersion", SCHEMA_VERSION)
                .put("id", id)
                .put("actionIri", actionIri)
                .put("actionVersion", actionVersion)
                .put("dataSource", dataSource);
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
}
