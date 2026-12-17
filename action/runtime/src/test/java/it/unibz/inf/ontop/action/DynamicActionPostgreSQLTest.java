package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import it.unibz.inf.ontop.rdf4j.repository.OntopRepository;
import org.eclipse.rdf4j.model.Value;
import org.eclipse.rdf4j.model.vocabulary.XSD;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.StringReader;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.*;
import static it.unibz.inf.ontop.action.ActionRegistryTest.load;
import static it.unibz.inf.ontop.action.ActionRegistryTest.resource;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

public class DynamicActionPostgreSQLTest {
    private static final String NS = "https://example.org/orders/";
    private static final String VERSION = "1.0.0";
    private static final byte[] KEY = new byte[32];
    private static final ActionPrincipal CALLER = new ActionPrincipal("north", "editor",
            Set.of("order_editor", "order_approver", "action_history"));

    private PGSimpleDataSource source;
    private OntopStandaloneSQLConfiguration ontology;
    private ActionRegistry registry;
    private ActionService service;
    private boolean ownsSchemas;

    @Before
    public void setUp() throws Exception {
        String url = System.getProperty("ontop.test.postgresql.url");
        assumeTrue("Set ontop.test.postgresql.url for PostgreSQL tests", url != null);
        source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getProperty("ontop.test.postgresql.user", "postgres"));
        source.setPassword(System.getProperty("ontop.test.postgresql.password", ""));
        sql(resource("/order-approval/orders.sql"), "CREATE TABLE app.order_notes (tenant_id TEXT, order_id BIGINT,"
                + " label TEXT NOT NULL, PRIMARY KEY (tenant_id, order_id), FOREIGN KEY (tenant_id, order_id)"
                + " REFERENCES app.orders (tenant_id, order_id) ON DELETE CASCADE)", resource("action-schema.sql"));
        ownsSchemas = true;
        var properties = new Properties();
        properties.setProperty("jdbc.url", url);
        properties.setProperty("jdbc.user", source.getUser());
        properties.setProperty("jdbc.password", source.getPassword());
        properties.setProperty("jdbc.driver", "org.postgresql.Driver");
        properties.setProperty("jdbc.fetchSize", "1");
        properties.setProperty("ontop.cache.query.size", "0");
        ontology = OntopStandaloneSQLConfiguration.defaultBuilder().properties(properties)
                .nativeOntopMappingFile(Path.of(getClass().getResource("/order-approval/orders.obda").toURI()).toFile())
                .build();
        registry = load(resource("order-actions.ttl"), resource("order-actions.yaml"));
        service = new ActionService(source, ontology, registry, KEY);
    }

    @After
    public void tearDown() throws SQLException {
        if (ownsSchemas) {
            sql("DROP TABLE dy_action.success_audit, dy_action.execution, dy_action.attempt, app.order_notes, app.orders",
                    "DROP SCHEMA dy_action, app");
        }
    }

    @Test
    public void checksEveryMappedColumnAtDeployment() throws Exception {
        registry.validateDatabase(source);
        String invalid = resource("order-actions.yaml").replace("SET status =", "SET mistyped_status =");
        var misconfigured = load(resource("order-actions.ttl"), invalid);
        var failure = assertThrows(SQLException.class, () -> misconfigured.validateDatabase(source));
        assertTrue(failure.getMessage().contains("app.orders (mistyped_status)"));
    }

    @Test
    public void createsApprovesAndDeletesAcrossPublishedActionTypes() throws Exception {
        ActionResult created = invoke("createOrder", 100, "create", key(100));
        assertEquals(Long.valueOf(0), created.getRowVersion());
        assertEquals(Map.of("create", 1, "describeCreation", 1), created.getAffectedRows());
        assertTrue(status(100, "PENDING"));
        ActionResult approved = invoke("approveOrder", 100, "approve", Map.of());
        assertEquals(Long.valueOf(1), approved.getRowVersion());
        assertTrue(status(100, "APPROVED"));
        assertEquals(PRECONDITION_FAILED, assertThrows(ActionExecutionException.class,
                () -> invoke("deleteOrder", 100, "deny-delete", Map.of())).getCode());
        invoke("createOrder", 101, "create-for-delete", key(101));
        ActionResult deleted = invoke("deleteOrder", 101, "delete", Map.of());
        assertNull(deleted.getRowVersion());
        assertFalse(status(101, "PENDING"));
        assertEquals(deleted.getExecutionId(), invoke("deleteOrder", 101, "delete", Map.of()).getExecutionId());
        assertEquals(4, service.history(CALLER, 20, 0).stream().filter(entry -> entry.getStatus().equals("SUCCEEDED")).count());
    }

    @Test
    public void rollsBackAllStepsAndRecordsTheFailure() throws Exception {
        sql("ALTER TABLE app.order_notes ADD CONSTRAINT simulate_failure CHECK (label <> 'created')");
        assertEquals(EXECUTION_FAILED, assertThrows(ActionExecutionException.class,
                () -> invoke("createOrder", 200, "second-step-fails", key(200))).getCode());
        assertFalse(status(200, "PENDING"));
        var entry = service.history(CALLER, 20, 0).get(0);
        assertEquals("FAILED", entry.getStatus());
        assertEquals("EXECUTION_FAILED", entry.getErrorCode());
        sql("ALTER TABLE app.order_notes DROP CONSTRAINT simulate_failure");
        assertEquals(2, invoke("createOrder", 200, "second-step-fails", key(200)).getAffectedRows().size());
        assertTrue(status(200, "PENDING"));
    }

    @Test
    public void rejectsAnAmbiguousVersionFromTheReadMappingBeforeWriting() throws Exception {
        String mapping = resource("/order-approval/orders.obda").replace("]]", "\n"
                + "mappingId OtherVersion\n"
                + "target ex:instance/{tenant_id}/{order_id} ex:rowVersion {prior_version}^^xsd:integer .\n"
                + "source SELECT tenant_id, order_id, row_version - 1 AS prior_version FROM app.orders\n"
                + "]]\n");
        var ambiguous = OntopStandaloneSQLConfiguration.defaultBuilder().jdbcUrl(source.getURL())
                .jdbcUser(source.getUser()).jdbcPassword(source.getPassword()).jdbcDriver("org.postgresql.Driver")
                .nativeOntopMappingReader(new StringReader(mapping)).build();
        var ambiguousService = new ActionService(source, ambiguous, registry, KEY);
        assertEquals(BINDING_ERROR, assertThrows(ActionExecutionException.class, () -> ambiguousService.execute(CALLER,
                NS + "approveOrder", VERSION, NS + "instance/north/42", "ambiguous", Map.of())).getCode());
        assertTrue(status(42, "PENDING"));
        var attempt = service.history(CALLER, 10, 0).get(0);
        assertEquals("FAILED", attempt.getStatus());
        assertEquals("BINDING_ERROR", attempt.getErrorCode());
        assertEquals(Long.valueOf(8), invoke("approveOrder", 42, "ambiguous", Map.of()).getRowVersion());
    }

    @Test
    public void enforcesTenantAndHistoryRolesAndRejectsInvalidCreationKey() throws Exception {
        assertEquals(INVALID_INPUT, assertThrows(ActionExecutionException.class,
                () -> invoke("createOrder", 300, "wrong-key", key(301))).getCode());
        var result = invoke("createOrder", 300, "create", key(300));
        var unrelated = new ActionPrincipal("north", "somebody-else", Set.of("action_history"));
        assertTrue(service.history(unrelated, 10, 0).isEmpty());
        assertEquals(EXECUTION_UNAVAILABLE, assertThrows(ActionExecutionException.class,
                () -> service.history(unrelated, result.getExecutionId())).getCode());
        var crossTenant = new ActionPrincipal("south", "auditor", Set.of("action_auditor"));
        assertTrue(service.history(crossTenant, 10, 0).isEmpty());
        var auditor = new ActionPrincipal("north", "auditor", Set.of("action_auditor"));
        assertEquals(result.getExecutionId(), service.history(auditor, result.getExecutionId()).getExecutionId());
        assertEquals(FORBIDDEN, assertThrows(ActionExecutionException.class,
                () -> service.history(new ActionPrincipal("north", "editor", Set.of("order_editor")), 10, 0)).getCode());
    }

    @Test
    public void migratesAndReplaysAnExistingApprovalReceipt() throws Exception {
        sql("DROP INDEX dy_action.execution_history_scope", "DROP TABLE dy_action.attempt",
                "ALTER TABLE dy_action.success_audit DROP COLUMN target_key, DROP COLUMN key_datatype,"
                        + " DROP COLUMN affected_rows, ALTER order_id SET NOT NULL, ALTER row_version SET NOT NULL,"
                        + " ALTER previous_version SET NOT NULL");
        UUID existing = UUID.randomUUID();
        String target = NS + "instance/north/42";
        var definition = registry.get(OrderApprovalAction.ACTION_IRI, VERSION, CALLER).definition;
        try (var connection = source.getConnection(); var statement = connection.prepareStatement("INSERT INTO"
                + " dy_action.execution (execution_id, tenant_id, actor_id, action_iri, action_version, idempotency_key,"
                + " target_iri, request_digest) VALUES (?, 'north', 'editor', ?, '1.0.0', 'legacy', ?, ?)")) {
            statement.setObject(1, existing);
            statement.setString(2, OrderApprovalAction.ACTION_IRI);
            statement.setString(3, target);
            statement.setBytes(4, new ActionRequestDigest(KEY).legacyApproval(definition, target, Map.of()));
            statement.executeUpdate();
        }
        sql("INSERT INTO dy_action.success_audit (execution_id, order_id, previous_version, row_version) VALUES ('"
                + existing + "', 42, 7, 8)", "UPDATE app.orders SET status='APPROVED', row_version=8 WHERE tenant_id='north'",
                resource("upgrade-order-approval.sql"));
        ActionResult replay = invoke("approveOrder", 42, "legacy", Map.of());
        assertEquals(existing, replay.getExecutionId());
        assertEquals(Long.valueOf(8), replay.getRowVersion());
        assertEquals(1, service.history(CALLER, 10, 0).size());
    }

    private ActionResult invoke(String name, long id, String key, Map<String, Value> inputs) throws ActionExecutionException {
        return service.execute(CALLER, NS + name, VERSION, NS + "instance/north/" + id, key, inputs);
    }

    private static Map<String, Value> key(long id) {
        return Map.of("orderId", ValueType.RDF.createLiteral(Long.toString(id), XSD.INTEGER));
    }

    private boolean status(long id, String status) throws Exception {
        try (var repository = OntopRepository.defaultRepository(ontology); var connection = repository.getConnection()) {
            return connection.prepareBooleanQuery("ASK { <" + NS + "instance/north/" + id + "> <" + NS
                    + "status> \"" + status + "\" }").evaluate();
        }
    }

    private void sql(String... statements) throws SQLException {
        try (Connection connection = source.getConnection(); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            for (String sql : statements) {
                statement.execute(sql);
            }
            connection.commit();
        }
    }
}
