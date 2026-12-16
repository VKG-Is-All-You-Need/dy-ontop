package it.unibz.inf.ontop.action.http;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import it.unibz.inf.ontop.action.ActionPrincipal;
import it.unibz.inf.ontop.action.ActionRegistry;
import it.unibz.inf.ontop.action.ActionService;
import it.unibz.inf.ontop.injection.OntopSQLOWLAPIConfiguration;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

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
    private static final String OWNER = "a".repeat(43);
    private static final String VIEWER = "b".repeat(43);
    private static final String AUDITOR = "c".repeat(43);
    private static final String OTHER_TENANT = "d".repeat(43);
    private static final ObjectMapper JSON = new ObjectMapper();

    private PGSimpleDataSource source;
    private boolean ownsSchemas;
    private ActionHttpServer server;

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
        ActionRegistry registry;
        try (var ttl = getClass().getResourceAsStream(ROOT + "order-actions.ttl");
             var yaml = getClass().getResourceAsStream(ROOT + "order-actions.yaml")) {
            registry = ActionRegistry.load("orders", ttl, yaml);
        }
        registry.validateDatabase(source);
        var service = new ActionService(source, ontology, registry, new byte[32]);
        server = new ActionHttpServer(new InetSocketAddress("127.0.0.1", 0), service, Map.of(
                digest(OWNER), new ActionPrincipal("north", "editor", Set.of("order_editor", "order_approver", "action_history")),
                digest(VIEWER), new ActionPrincipal("north", "viewer", Set.of("action_history")),
                digest(AUDITOR), new ActionPrincipal("north", "auditor", Set.of("action_auditor")),
                digest(OTHER_TENANT), new ActionPrincipal("south", "auditor", Set.of("action_auditor"))));
        server.start();
    }

    @After
    public void tearDown() throws SQLException {
        if (server != null) {
            server.close();
        }
        if (ownsSchemas) {
            try (var connection = source.getConnection(); var statement = connection.createStatement()) {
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

    private HttpResponse<String> request(String method, String path, String token, String key, String body)
            throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + server.getAddress().getPort() + path))
                .timeout(Duration.ofSeconds(15)).header("X-Tenant", "north").header("X-Roles", "order_editor,action_auditor");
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
