package it.unibz.inf.ontop.action.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.ActionService;
import it.unibz.inf.ontop.action.WorkflowConfiguration;
import it.unibz.inf.ontop.action.WorkflowService;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class ActionHttpPostgreSQLTest {
    private static final String ROOT = "/it/unibz/inf/ontop/action/";
    private static final String NS = "https://example.org/orders/";
    private static final String EXECUTIONS = "/v1/action-executions";
    private static final String APPLICATION = "/api/v2/ontologies/orders/actions/";
    private static final String PLANS = "/v1/agents/approvalAssistant/plans";
    private static final String RUNS = "/v1/automation-runs";
    private static final String OWNER = "a".repeat(43);
    private static final String VIEWER = "b".repeat(43);
    private static final String AUDITOR = "c".repeat(43);
    private static final String OTHER_TENANT = "d".repeat(43);
    private static final String OTHER_APPROVER = "e".repeat(43);
    private static final ObjectMapper JSON = new ObjectMapper();

    private PGSimpleDataSource source;
    private boolean ownsSchemas;
    private boolean ownsWorkflowTables;
    private ActionHttpServer server;
    private ActionRegistry registry;
    private ActionService service;
    private Map<String, ActionPrincipal> identities;
    private WorkflowService workflows;

    @Before
    public void setUp() throws Exception {
        String jdbcUrl = System.getProperty("ontop.test.postgresql.url");
        assumeTrue("Set ontop.test.postgresql.url for HTTP integration tests", jdbcUrl != null);
        source = new PGSimpleDataSource();
        source.setURL(jdbcUrl);
        source.setUser(System.getProperty("ontop.test.postgresql.user", "postgres"));
        source.setPassword(System.getProperty("ontop.test.postgresql.password", ""));
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute(resource("/orders-example/orders.sql"));
            statement.execute(resource(ROOT + "action-schema.sql"));
            connection.commit();
            ownsSchemas = true;
        }
        var properties = new Properties();
        properties.setProperty("jdbc.url", jdbcUrl);
        properties.setProperty("jdbc.user", source.getUser());
        properties.setProperty("jdbc.password", source.getPassword());
        properties.setProperty("jdbc.driver", "org.postgresql.Driver");
        properties.setProperty("ontop.cache.query.size", "0");
        var ontology = OntopSQLOWLAPIConfiguration.defaultBuilder().properties(properties)
                .ontologyFile(Path.of(getClass().getResource("/orders-example/orders.ttl").toURI()).toFile())
                .nativeOntopMappingFile(Path.of(getClass().getResource("/orders-example/orders.obda").toURI()).toFile())
                .build();
        try (var ttl = getClass().getResourceAsStream(ROOT + "order-actions.ttl");
             var yaml = getClass().getResourceAsStream(ROOT + "order-actions.yaml")) {
            registry = ActionRegistry.load("orders", ttl, yaml);
        }
        registry.validateDatabase(source);
        service = new ActionService(source, ontology, registry, new byte[32]);
        identities = Map.of(
                digest(OWNER), new ActionPrincipal("north", "editor", Set.of("order_editor", "order_approver", "action_history")),
                digest(VIEWER), new ActionPrincipal("north", "viewer", Set.of("action_history")),
                digest(AUDITOR), new ActionPrincipal("north", "auditor", Set.of("action_auditor")),
                digest(OTHER_TENANT), new ActionPrincipal("south", "auditor", Set.of("action_auditor")),
                digest(OTHER_APPROVER), new ActionPrincipal("north", "reviewer", Set.of("order_approver", "action_history")));
        server = new ActionHttpServer(new InetSocketAddress("127.0.0.1", 0), service, identities);
        server.start();
    }

    @After
    public void tearDown() throws SQLException {
        if (server != null) {
            server.close();
        }
        if (workflows != null) workflows.close();
        if (ownsSchemas) {
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                if (ownsWorkflowTables) {
                    statement.execute("DROP TABLE dy_action.automation_run, dy_action.automation_rule, dy_action.agent_plan");
                }
                statement.execute("DROP TABLE dy_action.success_audit, dy_action.execution, dy_action.attempt,"
                        + " app.order_notes, app.orders, app.order_identities;"
                        + " DROP FUNCTION app.preserve_order_identity(); DROP SCHEMA dy_action, app");
            }
        }
    }

    @Test
    public void servesCatalogDmlReplayAndScopedHistory() throws Exception {
        assertEquals(401, request("GET", "/v1/action-types", null, null, null).statusCode());
        assertEquals(3, success(request("GET", "/v1/action-types", OWNER, null, null)).size());
        assertEquals(0, success(request("GET", "/v1/action-types", VIEWER, null, null)).size());

        String integer = "{\"orderId\":{\"lexical\":\"77\",\"datatype\":\"http://www.w3.org/2001/XMLSchema#integer\"}}";
        String create = body("createOrder", 77, integer);
        assertEquals(403, request("POST", EXECUTIONS, VIEWER, "forbidden", create).statusCode());
        JsonNode created = success(request("POST", EXECUTIONS, OWNER, "create-77", create));
        assertEquals(0, created.get("rowVersion").asInt(-1));
        assertEquals(1, created.get("affectedRows").get("describeCreation").asInt());
        assertEquals(created, success(request("POST", EXECUTIONS, OWNER, "create-77", create)));
        assertEquals(409, request("POST", EXECUTIONS, OWNER, "create-77",
                create.replace("77", "78")).statusCode());
        assertEquals(8, success(request("POST", EXECUTIONS, OWNER, "approve-42", body("approveOrder", 42, "{}")))
                .get("rowVersion").asInt());
        JsonNode removed = success(request("POST", EXECUTIONS, OWNER, "delete-77", body("deleteOrder", 77, "{}")));
        assertTrue(removed.get("rowVersion").isNull());
        var reusedKey = request("POST", EXECUTIONS, OWNER, "recreate-77", create);
        assertEquals(409, reusedKey.statusCode());
        assertEquals("WRITE_CONFLICT", JSON.readTree(reusedKey.body()).get("code").asText());
        assertEquals(created, success(request("POST", EXECUTIONS, OWNER, "create-77", create)));

        String path = EXECUTIONS + "/" + created.get("executionId").asText();
        assertEquals(404, request("GET", path, VIEWER, null, null).statusCode());
        assertEquals(404, request("GET", path, OTHER_TENANT, null, null).statusCode());
        assertEquals("SUCCEEDED", success(request("GET", path, AUDITOR, null, null)).get("status").asText());
        assertEquals(5, success(request("GET", EXECUTIONS + "?limit=20", OWNER, null, null)).size());
        assertEquals(0, success(request("GET", EXECUTIONS, OTHER_TENANT, null, null)).size());
    }

    @Test
    public void rejectsPlaceholderOverridesAndAmbiguousJson() throws Exception {
        assertEquals(400, request("POST", EXECUTIONS, OWNER, "extra",
                body("approveOrder", 42, "{\"tenant\":{\"lexical\":\"south\",\"datatype\":\"http://www.w3.org/2001/XMLSchema#string\"}}"))
                .statusCode());
        assertEquals(400, request("POST", EXECUTIONS, OWNER, "duplicate",
                body("approveOrder", 42, "{}").replace("\"inputs\":", "\"inputs\":{},\"inputs\":"))
                .statusCode());
        assertEquals(400, request("POST", EXECUTIONS, OWNER, null, body("approveOrder", 42, "{}")).statusCode());
        assertEquals(413, request("POST", EXECUTIONS, OWNER, "oversize", " ".repeat(65_537)).statusCode());
    }

    @Test
    public void configuredFoundryActionsValidateAndReturnObjectEdits() throws Exception {
        startWorkflows();
        var catalog = success(request("GET", "/v1/workflows", OWNER, null, null));
        assertEquals("orders", catalog.path("ontology").asText());
        assertEquals(3, catalog.path("actionTypes").size());
        var approval = catalog.path("actionTypes").get(0);
        assertEquals("approveOrder", approval.path("apiName").asText());
        assertEquals("order", approval.path("parameters").get(0).path("name").asText());
        assertEquals("http://www.w3.org/2001/XMLSchema#integer", approval.path("parameters").get(0).path("datatype").asText());
        assertTrue(approval.path("parameters").get(0).path("required").asBoolean());
        assertEquals(0, success(request("GET", "/v1/workflows", VIEWER, null, null)).path("actionTypes").size());
        assertEquals("approvalAssistant", catalog.path("agents").get(0).path("apiName").asText());

        String dryRun = "{\"parameters\":{\"order\":42},\"options\":{\"mode\":\"VALIDATE_ONLY\"}}";
        var checked = apply("approveOrder", OWNER, null, dryRun);
        assertEquals("VALID", success(checked).path("validation").path("result").asText());
        assertFalse(checked.headers().firstValue("X-Dy-Execution-Id").isPresent());
        assertEquals(0, success(request("GET", EXECUTIONS, OWNER, null, null)).size());

        String execution = "{\"parameters\":{\"order\":42},\"options\":{\"mode\":\"VALIDATE_AND_EXECUTE\","
                + "\"returnEdits\":\"ALL_V2_WITH_DELETIONS\"}}";
        var applied = apply("approveOrder", OWNER, "osdk-approve", execution);
        var edit = success(applied).path("edits").path("edits").get(0);
        assertEquals("modifyObject", edit.path("type").asText());
        assertEquals("Order", edit.path("objectType").asText());
        assertEquals(42, edit.path("primaryKey").asInt());
        assertEquals(applied.headers().firstValue("X-Dy-Execution-Id"),
                apply("approveOrder", OWNER, "osdk-approve", execution).headers().firstValue("X-Dy-Execution-Id"));

        var rejected = apply("approveOrder", OWNER, null, dryRun);
        var validation = success(rejected).path("validation");
        assertEquals("INVALID", validation.path("result").asText());
        var criterion = validation.path("submissionCriteria").get(0);
        assertEquals("INVALID", criterion.path("result").asText());
        assertFalse(criterion.path("configuredFailureMessage").asText().isEmpty());
        assertEquals("PRECONDITION_FAILED", rejected.headers().firstValue("X-Dy-Validation-Code").orElseThrow());
        assertEquals(1, success(request("GET", EXECUTIONS, OWNER, null, null)).size());
        var forbidden = apply("approveOrder", VIEWER, null, dryRun);
        assertEquals(403, forbidden.statusCode());
        assertEquals("PERMISSION_DENIED", JSON.readTree(forbidden.body()).path("errorCode").asText());
        assertEquals(403, apply("approveOrder", VIEWER, null, "{\"parameters\":{\"order\":42,\"unknown\":true}}").statusCode());
        assertEquals(400, apply("approveOrder", OWNER, null, "{\"parameters\":{\"order\":42},"
                + "\"options\":{\"mode\":\"VALIDATE_AND_EXECUTE\",\"returnEdits\":\"unknown\"}}").statusCode());
    }

    @Test
    public void suggestsAuthorizedActionsForTheSelectedGraphObject() throws Exception {
        startWorkflows();
        String selected = "{\"targetIri\":\"" + NS + "instance/north/9007199254740993\"}";
        String endpoint = "/v1/action-suggestions";
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("INSERT INTO app.orders (tenant_id, order_id, row_version, status) VALUES"
                    + " ('north', 9007199254740993, 7, 'PENDING'), ('south', 9007199254740993, 7, 'PENDING'),"
                    + " ('north', 74, 7, 'APPROVED')");
        }
        assertEquals(401, request("POST", endpoint, null, null, selected).statusCode());
        assertTrue(success(request("POST", endpoint, VIEWER, null, selected)).path("suggestions").isEmpty());
        assertTrue(success(request("POST", endpoint, OWNER, null, selected.replace("/north/", "/south/")))
                .path("suggestions").isEmpty());
        var blocked = success(request("POST", endpoint, OWNER, null, selected.replace("9007199254740993", "74")))
                .path("suggestions").get(0);
        assertEquals("BLOCKED", blocked.path("status").asText());
        assertTrue(blocked.path("message").asText().contains("precondition"));
        var available = success(request("POST", endpoint, OWNER, null, selected));
        assertEquals("orders", available.path("ontology").asText());
        assertEquals(2, available.path("suggestions").size());
        var approval = available.path("suggestions").get(0);
        assertEquals("approveOrder", approval.path("actionType").path("apiName").asText());
        assertEquals("READY", approval.path("status").asText());
        assertEquals("9007199254740993", approval.path("parameters").path("order").textValue());
        assertEquals("Reviewed from a query result", approval.path("parameters").path("note").textValue());
        assertEquals("7", approval.path("reviewedVersion").textValue());
        assertTrue(success(request("GET", EXECUTIONS, OWNER, null, null)).isEmpty());

        String apply = APPLICATION + "approveOrder/apply";
        var headers = Map.of("X-Dy-Action-Revision", approval.path("actionRevision").textValue(),
                "X-Dy-Reviewed-Version", approval.path("reviewedVersion").textValue());
        String execute = "{\"parameters\":" + approval.path("parameters") + "}";
        var different = request("POST", apply, OWNER, "suggested-approval", execute.replace("9007199254740993", "42"), headers);
        assertEquals("WRITE_CONFLICT", different.headers().firstValue("X-Dy-Validation-Code").orElseThrow());
        var edited = request("POST", apply, OWNER, "suggested-approval", execute.replace("Reviewed from a query result", "edited"), headers);
        assertEquals("WRITE_CONFLICT", edited.headers().firstValue("X-Dy-Validation-Code").orElseThrow());
        var committed = request("POST", apply, OWNER, "suggested-approval", execute, headers);
        assertEquals("VALID", success(committed).path("validation").path("result").asText());
        var replay = request("POST", apply, OWNER, "suggested-approval", execute, headers);
        assertEquals(committed.headers().firstValue("X-Dy-Execution-Id").orElseThrow(),
                replay.headers().firstValue("X-Dy-Execution-Id").orElseThrow());
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT status, decision_note FROM app.orders"
                     + " WHERE tenant_id = 'north' AND order_id = 9007199254740993")) {
            assertTrue(rows.next());
            assertEquals("APPROVED", rows.getString(1));
            assertEquals("Reviewed from a query result", rows.getString(2));
        }
    }

    @Test
    public void reviewedExecutionRejectsVersionDriftAndReplaysTheSameReceipt() throws Exception {
        startWorkflows();
        String path = APPLICATION + "approveOrder/apply";
        String dryRun = "{\"parameters\":{\"order\":42},\"options\":{\"mode\":\"VALIDATE_ONLY\"}}";
        String execution = "{\"parameters\":{\"order\":42}}";
        var preflight = apply("approveOrder", OWNER, null, dryRun);
        String revision = preflight.headers().firstValue("X-Dy-Action-Revision").orElseThrow();
        assertEquals("7", preflight.headers().firstValue("X-Dy-Reviewed-Version").orElseThrow());
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate("UPDATE app.orders SET row_version = 8 WHERE order_id = 42"));
        }
        var stale = request("POST", path, OWNER, "reviewed-42", execution,
                Map.of("X-Dy-Action-Revision", revision, "X-Dy-Reviewed-Version", "7"));
        assertEquals("WRITE_CONFLICT", stale.headers().firstValue("X-Dy-Validation-Code").orElseThrow());
        var history = success(request("GET", EXECUTIONS, OWNER, null, null));
        assertEquals(1, history.size());
        assertEquals("WRITE_CONFLICT", history.get(0).path("errorCode").asText());

        var current = Map.of("X-Dy-Action-Revision", revision, "X-Dy-Reviewed-Version", "8");
        var accepted = request("POST", path, OWNER, "reviewed-42", execution, current);
        assertEquals("VALID", success(accepted).path("validation").path("result").asText());
        String executionId = accepted.headers().firstValue("X-Dy-Execution-Id").orElseThrow();
        var replay = request("POST", path, OWNER, "reviewed-42", execution, current);
        assertEquals(executionId, replay.headers().firstValue("X-Dy-Execution-Id").orElseThrow());
        String previewTwoRevision = "QAMfEIngb31nCxTThsZews7Ij06FQdlC_nMQZh9CU8o";
        var upgraded = request("POST", path, OWNER, "reviewed-42", execution,
                Map.of("X-Dy-Action-Revision", previewTwoRevision, "X-Dy-Reviewed-Version", "8"));
        assertEquals(executionId, upgraded.headers().firstValue("X-Dy-Execution-Id").orElseThrow());
        try (var connection = source.getConnection(); var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT status, row_version FROM app.orders WHERE order_id = 42")) {
            assertTrue(result.next());
            assertEquals("APPROVED", result.getString(1));
            assertEquals(9, result.getLong(2));
        }
    }

    @Test
    public void configuredAgentPinsReviewedVersionAndKeepsConfirmationScopedAndIdempotent() throws Exception {
        startWorkflows();
        JsonNode stale = plan(42);
        String stalePath = PLANS + "/" + stale.path("planId").asText() + "/apply";
        assertEquals(7, stale.path("reviewedVersion").asInt());
        assertEquals(0, success(request("GET", EXECUTIONS, OWNER, null, null)).size());
        assertEquals(404, request("POST", stalePath, OTHER_APPROVER, null, null).statusCode());
        success(apply("approveOrder", OWNER, "manual-approval", "{\"parameters\":{\"order\":42}}"));
        var conflict = request("POST", stalePath, OWNER, null, null);
        assertEquals(409, conflict.statusCode());
        assertEquals("WRITE_CONFLICT", JSON.readTree(conflict.body()).path("code").asText());

        success(apply("createOrder", OWNER, "new-order-for-plan", "{\"parameters\":{\"orderId\":74}}"));
        String approvedPath = PLANS + "/" + plan(74).path("planId").asText() + "/apply";
        JsonNode receipt = success(request("POST", approvedPath, OWNER, null, null));
        assertEquals(1, receipt.path("rowVersion").asInt());
        startWorkflows();
        assertEquals(receipt, success(request("POST", approvedPath, OWNER, null, null)));
    }

    @Test
    public void configuredAutomationConsumesOnlyCommittedNewObjectsAndCatchesUpAfterRestart() throws Exception {
        success(request("POST", EXECUTIONS, OWNER, "existing-before-rule", body("createOrder", 1100,
                "{\"orderId\":{\"lexical\":\"1100\",\"datatype\":\"http://www.w3.org/2001/XMLSchema#integer\"}}")));
        startWorkflows();
        String low = "{\"parameters\":{\"orderId\":999}}";
        success(apply("createOrder", OWNER, "below-threshold", low));
        assertEquals("SKIPPED", awaitRun(999, "SKIPPED").path("status").asText());

        String high = "{\"parameters\":{\"orderId\":1101}}";
        String created = apply("createOrder", OWNER, "event-key", high).headers().firstValue("X-Dy-Execution-Id").orElseThrow();
        var approved = awaitRun(1101, "SUCCEEDED");
        assertEquals(created, approved.path("sourceExecutionId").asText());
        assertNotEquals(created, approved.path("effectExecutionId").asText());
        assertEquals(created, apply("createOrder", OWNER, "event-key", high).headers().firstValue("X-Dy-Execution-Id").orElseThrow());
        assertEquals(2, success(request("GET", RUNS, OWNER, null, null)).size());
        assertEquals(0, success(request("GET", RUNS, OTHER_TENANT, null, null)).size());

        workflows.close();
        success(apply("createOrder", OWNER, "while-stopped", "{\"parameters\":{\"orderId\":1102}}"));
        startWorkflows();
        awaitRun(1102, "SUCCEEDED");
        assertEquals(3, success(request("GET", RUNS, OWNER, null, null)).size());
    }

    @Test
    public void rejectsConfigReferencingUnknownActionsOrMismatchedTargetTemplates() throws Exception {
        String yaml = resource("/orders-example/workflows.yaml");
        assertThrows(IllegalArgumentException.class, () -> configuration(yaml.replace("actionType: approveOrder", "actionType: missing")));
        assertThrows(IllegalArgumentException.class, () -> configuration(yaml.replace("/instance/{tenant}/{key}", "/wrong/{tenant}/{key}")));
        assertThrows(IllegalArgumentException.class, () -> configuration(yaml.replace("note: Reviewed from a query result", "order: 42")));
        assertThrows(IllegalArgumentException.class, () -> configuration(yaml.replace("note: Reviewed from a query result", "note: true")));
    }

    private void startWorkflows() throws Exception {
        server.close();
        if (workflows != null) workflows.close();
        if (!ownsWorkflowTables) {
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
                statement.execute(resource(ROOT + "workflow-schema.sql"));
            }
            ownsWorkflowTables = true;
        }
        workflows = new WorkflowService(source, service, configuration(resource("/orders-example/workflows.yaml")), identities.values());
        workflows.checkSchema();
        workflows.start(35);
        server = new ActionHttpServer(new InetSocketAddress("127.0.0.1", 0), service, identities, workflows);
        server.start();
    }

    private WorkflowConfiguration configuration(String yaml) throws IOException {
        return WorkflowConfiguration.load(new ByteArrayInputStream(yaml.getBytes(StandardCharsets.UTF_8)), registry);
    }

    private HttpResponse<String> apply(String action, String token, String key, String body) throws Exception {
        return request("POST", APPLICATION + action + "/apply", token, key, body);
    }

    private JsonNode plan(int id) throws Exception {
        var response = request("POST", PLANS, OWNER, null, "{\"parameters\":{\"order\":" + id + "}}");
        assertEquals(response.body(), 201, response.statusCode());
        return JSON.readTree(response.body());
    }

    private JsonNode awaitRun(int orderId, String status) throws Exception {
        long until = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (System.nanoTime() < until) {
            for (JsonNode run : success(request("GET", RUNS, OWNER, null, null))) {
                if (run.path("targetIri").asText().endsWith("/" + orderId) && status.equals(run.path("status").asText())) {
                    return run;
                }
            }
            Thread.sleep(35);
        }
        throw new AssertionError("Automation did not reach " + status + " for " + orderId);
    }

    private HttpResponse<String> request(String method, String path, String token, String key, String body)
            throws IOException, InterruptedException {
        return request(method, path, token, key, body, Map.of());
    }

    private HttpResponse<String> request(String method, String path, String token, String key, String body,
                                         Map<String, String> headers) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .timeout(Duration.ofSeconds(15)).header("X-Tenant", "north").header("X-Roles", "order_editor,action_auditor");
        headers.forEach(request::header);
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        return HttpClient.newHttpClient().send(request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private static String body(String name, int id, String inputs) {
        return "{\"actionIri\":\"" + NS + name + "\",\"actionVersion\":\"1.0.0\",\"targetIri\":\""
                + NS + "instance/north/" + id + "\",\"inputs\":" + inputs + "}";
    }

    private static JsonNode success(HttpResponse<String> response) throws IOException {
        assertEquals(response.body(), 200, response.statusCode());
        return JSON.readTree(response.body());
    }

    private static String digest(String token) throws Exception {
        var hex = new StringBuilder();
        for (byte value : MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.US_ASCII))) {
            hex.append(String.format("%02x", value & 0xff));
        }
        return hex.toString();
    }

    private static String resource(String name) throws IOException {
        try (var input = Objects.requireNonNull(ActionHttpPostgreSQLTest.class.getResourceAsStream(name), name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
