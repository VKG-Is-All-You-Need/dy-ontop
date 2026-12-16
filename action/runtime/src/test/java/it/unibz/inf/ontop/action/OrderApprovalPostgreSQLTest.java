package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import it.unibz.inf.ontop.rdf4j.repository.OntopRepository;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.postgresql.ds.PGSimpleDataSource;

import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.EXECUTION_FAILED;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.FORBIDDEN;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.IDEMPOTENCY_CONFLICT;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.OUTCOME_UNKNOWN;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.PRECONDITION_FAILED;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.TARGET_UNAVAILABLE;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.WRITE_CONFLICT;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

public class OrderApprovalPostgreSQLTest {
    private static final String NS = "https://example.org/orders/";
    private static final String ORDER = NS + "instance/north/42";
    private static final ActionPrincipal APPROVER = new ActionPrincipal("north", "reviewer-1",
            Set.of(OrderApprovalAction.REQUIRED_ROLE));
    private static final byte[] TEST_DIGEST_KEY = new byte[32];

    private String jdbcUrl;
    private String jdbcUser;
    private String jdbcPassword;
    private PGSimpleDataSource dataSource;
    private OntopStandaloneSQLConfiguration ontology;
    private OrderApprovalAction action;
    private boolean ownsSchemas;

    @Before
    public void setUp() throws Exception {
        jdbcUrl = System.getProperty("ontop.test.postgresql.url");
        assumeTrue("Set ontop.test.postgresql.url to run the PostgreSQL integration tests", jdbcUrl != null);
        jdbcUser = System.getProperty("ontop.test.postgresql.user", "postgres");
        jdbcPassword = System.getProperty("ontop.test.postgresql.password", "");
        dataSource = configure(new PGSimpleDataSource());
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            connection.setAutoCommit(false);
            statement.execute(readResource("/order-approval/orders.sql"));
            statement.execute(readResource("/it/unibz/inf/ontop/action/action-schema.sql"));
            connection.commit();
            ownsSchemas = true;
        }

        var properties = new Properties();
        properties.setProperty("jdbc.url", jdbcUrl);
        properties.setProperty("jdbc.user", jdbcUser);
        properties.setProperty("jdbc.password", jdbcPassword);
        properties.setProperty("jdbc.driver", "org.postgresql.Driver");
        properties.setProperty("jdbc.fetchSize", "1");
        properties.setProperty("ontop.cache.query.size", "0");
        ontology = OntopStandaloneSQLConfiguration.defaultBuilder()
                .properties(properties)
                .nativeOntopMappingFile(Path.of(Objects.requireNonNull(getClass().getResource("/order-approval/orders.obda"))
                        .toURI()).toFile())
                .build();
        action = new OrderApprovalAction(dataSource, ontology, TEST_DIGEST_KEY);
    }

    @After
    public void tearDown() throws SQLException {
        if (ownsSchemas) {
            try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
                statement.execute("DROP TABLE dy_action.success_audit, dy_action.execution, dy_action.attempt, app.orders;"
                        + "DROP SCHEMA dy_action, app");
            }
        }
    }

    @Test
    public void approvesMappedOrderAndWritesSuccessAudit() throws Exception {
        String note = "Approved after reviewing the customer's order";
        OrderApprovalResult result = action.approve(APPROVER, ORDER, "approval-42", note);

        assertEquals(42, result.getOrderId());
        assertEquals(8, result.getRowVersion());
        assertOrder("north", "APPROVED", 8, note);
        assertOrder("south", "PENDING", 3, null);
        assertCounts(1, 1);

        try (var repository = OntopRepository.defaultRepository(ontology); var read = repository.getConnection()) {
            var ask = read.prepareBooleanQuery("ASK { <" + ORDER + "> <" + NS + "status> \"APPROVED\" }");
            assertTrue(ask.evaluate());
        }

        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT e.tenant_id, e.actor_id, e.action_version,"
                     + " a.previous_version, a.row_version FROM dy_action.execution e"
                     + " JOIN dy_action.success_audit a ON a.execution_id = e.execution_id WHERE e.execution_id = ?")) {
            statement.setObject(1, result.getExecutionId());
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals("north", row.getString("tenant_id"));
                assertEquals("reviewer-1", row.getString("actor_id"));
                assertEquals(OrderApprovalAction.VERSION, row.getString("action_version"));
                assertEquals(7, row.getLong("previous_version"));
                assertEquals(8, row.getLong("row_version"));
            }
        }
    }

    @Test
    public void rejectsUnprivilegedTenantAndFailedAskBeforeWriting() throws Exception {
        ActionPrincipal noRole = new ActionPrincipal("north", "reader", Set.of());
        ActionPrincipal otherTenant = new ActionPrincipal("south", "reviewer-1", Set.of(OrderApprovalAction.REQUIRED_ROLE));
        assertEquals(FORBIDDEN, assertThrows(ActionExecutionException.class,
                () -> action.approve(noRole, ORDER, "no-role", null)).getCode());
        assertEquals(TARGET_UNAVAILABLE, assertThrows(ActionExecutionException.class,
                () -> action.approve(otherTenant, ORDER, "cross-tenant", null)).getCode());
        assertEquals(PRECONDITION_FAILED, assertThrows(ActionExecutionException.class,
                () -> action.approve(APPROVER, NS + "instance/north/46", "cancelled", null)).getCode());
        assertOrder("north", "PENDING", 7, null);
        assertCounts(0, 0);
    }

    @Test
    public void rollsBackUpdateAndIdempotencyClaimWhenAuditInsertFails() throws Exception {
        executeSql("ALTER TABLE dy_action.success_audit"
                + " ADD CONSTRAINT reject_this_audit CHECK (order_id <> 42)");
        var failure = assertThrows(ActionExecutionException.class,
                () -> action.approve(APPROVER, ORDER, "audit-rollback", "initial approval"));
        assertEquals(EXECUTION_FAILED, failure.getCode());
        assertTrue(failure.getCause() instanceof SQLException);
        assertEquals("23514", ((SQLException) failure.getCause()).getSQLState());
        assertOrder("north", "PENDING", 7, null);
        assertCounts(0, 0);

        executeSql("ALTER TABLE dy_action.success_audit DROP CONSTRAINT reject_this_audit");
        assertEquals(8, action.approve(APPROVER, ORDER, "audit-rollback", "initial approval").getRowVersion());
        assertOrder("north", "APPROVED", 8, "initial approval");
        assertCounts(1, 1);
    }

    @Test
    public void concurrentApprovalsOfSameVersionProduceOneWriteConflict() throws Exception {
        var bothPassedAsk = new CyclicBarrier(2);
        var concurrentAction = new OrderApprovalAction(intercept(new JdbcProbe() {
            @Override
            public void beforePrepare(String sql) throws SQLException {
                if (sql.startsWith("UPDATE app.orders")) {
                    try {
                        bothPassedAsk.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("Interrupted while staging concurrent updates", e);
                    } catch (BrokenBarrierException | TimeoutException e) {
                        throw new SQLException("Both actions must reach the guarded UPDATE", e);
                    }
                }
            }
        }), ontology, TEST_DIGEST_KEY);

        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> concurrentAction.approve(APPROVER, ORDER, "concurrent-1", null));
            var second = workers.submit(() -> concurrentAction.approve(APPROVER, ORDER, "concurrent-2", null));
            int successes = 0;
            int conflicts = 0;
            for (var future : List.of(first, second)) {
                try {
                    assertEquals(8, future.get(30, TimeUnit.SECONDS).getRowVersion());
                    successes++;
                } catch (ExecutionException e) {
                    assertTrue(e.getCause() instanceof ActionExecutionException);
                    assertEquals(WRITE_CONFLICT, ((ActionExecutionException) e.getCause()).getCode());
                    conflicts++;
                }
            }
            assertEquals(1, successes);
            assertEquals(1, conflicts);
        } finally {
            workers.shutdownNow();
        }
        assertOrder("north", "APPROVED", 8, null);
        assertCounts(1, 1);
    }

    @Test
    public void sameKeyJoinsConcurrentExecutionAndRejectsDifferentPayload() throws Exception {
        var bothAttemptedClaim = new CountDownLatch(2);
        var concurrentAction = new OrderApprovalAction(intercept(new JdbcProbe() {
            @Override
            public void beforePrepare(String sql) throws SQLException {
                if (sql.startsWith("INSERT INTO dy_action.execution")) {
                    bothAttemptedClaim.countDown();
                }
                if (sql.startsWith("UPDATE app.orders")) {
                    try {
                        if (!bothAttemptedClaim.await(15, TimeUnit.SECONDS)) {
                            throw new SQLException("Both actions must attempt the idempotency claim");
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("Interrupted while staging duplicate requests", e);
                    }
                }
            }
        }), ontology, TEST_DIGEST_KEY);

        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = workers.submit(() -> concurrentAction.approve(APPROVER, ORDER, "same-key", "original"));
            var second = workers.submit(() -> concurrentAction.approve(APPROVER, ORDER, "same-key", "original"));
            OrderApprovalResult one = first.get(30, TimeUnit.SECONDS);
            OrderApprovalResult two = second.get(30, TimeUnit.SECONDS);
            assertEquals(one.getExecutionId(), two.getExecutionId());
            assertEquals(one.getOrderId(), two.getOrderId());
            assertEquals(8, one.getRowVersion());
            assertEquals(8, two.getRowVersion());
        } finally {
            workers.shutdownNow();
        }
        assertEquals(IDEMPOTENCY_CONFLICT, assertThrows(ActionExecutionException.class,
                () -> action.approve(APPROVER, ORDER, "same-key", "changed")).getCode());
        assertOrder("north", "APPROVED", 8, "original");
        assertCounts(1, 1);
    }

    @Test
    public void retriesLostCommitAcknowledgementWithTheOriginalResult() throws Exception {
        var loseFirstAck = new AtomicBoolean(true);
        var actionWithTransportFailure = new OrderApprovalAction(intercept(new JdbcProbe() {
            @Override
            public void afterCommit() throws SQLException {
                if (loseFirstAck.getAndSet(false)) {
                    throw new SQLException("Simulated connection failure after the server committed", "08006");
                }
            }
        }), ontology, TEST_DIGEST_KEY);
        assertEquals(OUTCOME_UNKNOWN, assertThrows(ActionExecutionException.class,
                () -> actionWithTransportFailure.approve(APPROVER, ORDER, "lost-ack", null)).getCode());

        UUID committedId;
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT execution_id FROM dy_action.success_audit")) {
            assertTrue(row.next());
            committedId = row.getObject(1, UUID.class);
        }
        OrderApprovalResult retry = action.approve(APPROVER, ORDER, "lost-ack", null);
        assertEquals(committedId, retry.getExecutionId());
        assertEquals(8, retry.getRowVersion());
        assertOrder("north", "APPROVED", 8, null);
        assertCounts(1, 1);
    }

    @Test
    public void retriesWhenTheConnectionClosesBeforeCommitReachesPostgres() throws Exception {
        var actionWithTransportFailure = new OrderApprovalAction(intercept(new JdbcProbe() {
            @Override
            public void beforeCommit(Connection connection) throws SQLException {
                connection.close();
            }
        }), ontology, TEST_DIGEST_KEY);
        assertEquals(OUTCOME_UNKNOWN, assertThrows(ActionExecutionException.class,
                () -> actionWithTransportFailure.approve(APPROVER, ORDER, "lost-before-commit", null)).getCode());
        assertOrder("north", "PENDING", 7, null);
        assertCounts(0, 0);

        OrderApprovalResult retry = action.approve(APPROVER, ORDER, "lost-before-commit", null);
        assertEquals(8, retry.getRowVersion());
        assertOrder("north", "APPROVED", 8, null);
        assertCounts(1, 1);
    }

    private PGSimpleDataSource configure(PGSimpleDataSource source) {
        source.setURL(jdbcUrl);
        source.setUser(jdbcUser);
        source.setPassword(jdbcPassword);
        source.setSocketTimeout(20);
        return source;
    }

    private PGSimpleDataSource intercept(JdbcProbe probe) {
        return configure(new PGSimpleDataSource() {
            @Override
            public Connection getConnection() throws SQLException {
                Connection physical = super.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                            if (method.getName().equals("prepareStatement")) {
                                probe.beforePrepare((String) args[0]);
                            }
                            if (method.getName().equals("commit")) {
                                probe.beforeCommit(physical);
                            }
                            Object result;
                            try {
                                result = method.invoke(physical, args);
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                            if (method.getName().equals("commit")) {
                                probe.afterCommit();
                            }
                            return result;
                        });
            }
        });
    }

    private void assertOrder(String tenant, String status, long version, String note) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.prepareStatement("SELECT status, row_version, decision_note FROM app.orders"
                     + " WHERE tenant_id = ? AND order_id = 42")) {
            statement.setString(1, tenant);
            try (var row = statement.executeQuery()) {
                assertTrue(row.next());
                assertEquals(status, row.getString("status"));
                assertEquals(version, row.getLong("row_version"));
                assertEquals(note, row.getString("decision_note"));
            }
        }
    }

    private void assertCounts(int executions, int audits) throws SQLException {
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement();
             var row = statement.executeQuery("SELECT (SELECT count(*) FROM dy_action.execution),"
                     + " (SELECT count(*) FROM dy_action.success_audit)")) {
            assertTrue(row.next());
            assertEquals(executions, row.getInt(1));
            assertEquals(audits, row.getInt(2));
        }
    }

    private void executeSql(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); var statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String readResource(String name) throws IOException {
        try (InputStream input = Objects.requireNonNull(OrderApprovalPostgreSQLTest.class.getResourceAsStream(name), name)) {
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private interface JdbcProbe {
        default void beforePrepare(String sql) throws SQLException {
        }

        default void beforeCommit(Connection connection) throws SQLException {
        }

        default void afterCommit() throws SQLException {
        }
    }
}
