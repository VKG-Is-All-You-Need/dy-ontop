package it.unibz.inf.ontop.answering.connection;

import com.google.common.collect.ImmutableMap;
import it.unibz.inf.ontop.answering.reformulation.QueryReformulator;
import it.unibz.inf.ontop.evaluator.QueryContext;
import it.unibz.inf.ontop.exception.OntopConnectionException;
import it.unibz.inf.ontop.exception.OntopQueryEngineException;
import it.unibz.inf.ontop.injection.OntopStandaloneSQLConfiguration;
import it.unibz.inf.ontop.query.AskQuery;
import it.unibz.inf.ontop.query.RDF4JQueryFactory;
import it.unibz.inf.ontop.query.SelectQuery;
import org.eclipse.rdf4j.model.impl.SimpleValueFactory;
import org.eclipse.rdf4j.query.QueryLanguage;
import org.eclipse.rdf4j.query.impl.MapBindingSet;
import org.eclipse.rdf4j.query.parser.QueryParserUtil;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.StringReader;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Properties;
import java.util.UUID;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

public class TransactionalQueryPostgreSQLTest {
    private static final String NS = "https://example.org/transaction-test/";
    private static final String SELECT_VERSION = "SELECT ?version WHERE { ?target <" + NS + "version> ?version }";
    private static final String ASK_PENDING = "ASK { ?target <" + NS + "status> \"PENDING\" }";

    private final Properties properties = new Properties();
    private String table;
    private TransactionalQueryExecutor executor;
    private QueryReformulator reformulator;
    private QueryContext context;
    private SelectQuery selectVersion;
    private AskQuery askPending;

    @Before
    public void setUp() throws Exception {
        String jdbcUrl = System.getProperty("ontop.test.postgresql.url");
        assumeTrue("Set ontop.test.postgresql.url to run the PostgreSQL integration tests", jdbcUrl != null);
        properties.setProperty("jdbc.url", jdbcUrl);
        properties.setProperty("jdbc.user", System.getProperty("ontop.test.postgresql.user", "postgres"));
        properties.setProperty("jdbc.password", System.getProperty("ontop.test.postgresql.password", ""));
        properties.setProperty("jdbc.driver", "org.postgresql.Driver");
        properties.setProperty("jdbc.fetchSize", "500");
        table = "dy_action_test_" + UUID.randomUUID().toString().replace("-", "");
        try (Connection connection = openConnection(); var statement = connection.createStatement()) {
            statement.executeUpdate("CREATE TABLE " + table
                    + " (id INTEGER PRIMARY KEY, version INTEGER NOT NULL, status VARCHAR(20) NOT NULL)");
            statement.executeUpdate("INSERT INTO " + table + " VALUES (1, 7, 'PENDING'), (2, 0, 'PENDING')");
        }

        String mapping = "[PrefixDeclaration]\n"
                + "ex: " + NS + "\n\n"
                + "[MappingDeclaration] @collection [[\n"
                + "mappingId ReadOrder\n"
                + "target ex:order/{id} ex:version {version} ; ex:status {status} .\n"
                + "source SELECT id, version, status FROM " + table + "\n"
                + "]]\n";
        var configuration = OntopStandaloneSQLConfiguration.defaultBuilder()
                .properties(properties)
                .nativeOntopMappingReader(new StringReader(mapping))
                .build();
        reformulator = configuration.loadQueryReformulator();
        executor = configuration.getInjector().getInstance(TransactionalQueryExecutor.class);
        context = reformulator.getQueryContextFactory().create(ImmutableMap.of());

        var factory = configuration.getInjector().getInstance(RDF4JQueryFactory.class);
        var bindings = new MapBindingSet();
        bindings.addBinding("target", SimpleValueFactory.getInstance().createIRI(NS + "order/1"));
        selectVersion = factory.createSelectQuery(SELECT_VERSION,
                QueryParserUtil.parseTupleQuery(QueryLanguage.SPARQL, SELECT_VERSION, null), bindings);
        askPending = factory.createAskQuery(ASK_PENDING,
                QueryParserUtil.parseBooleanQuery(QueryLanguage.SPARQL, ASK_PENDING, null), bindings);
    }

    @After
    public void tearDown() throws SQLException {
        if (table != null) {
            try (Connection connection = openConnection(); var statement = connection.createStatement()) {
                statement.executeUpdate("DROP TABLE IF EXISTS " + table);
            }
        }
    }

    @Test
    public void selectAndAskLeaveCommitAndRollbackToTheCaller() throws Exception {
        try (Connection transaction = openConnection(); Connection observer = openConnection()) {
            transaction.setAutoCommit(false);
            markApproved(transaction);

            assertEquals(8, readVersion(transaction));
            assertEquals(7, storedVersion(observer));
            assertFalse(executor.executeAsk(transaction, reformulator, askPending, context));
            assertEquals(7, storedVersion(observer));
            assertFalse(transaction.getAutoCommit());

            var allVersions = reformulator.getInputQueryFactory().createSelectQuery(SELECT_VERSION);
            assertEquals(1, executor.executeSelect(transaction, reformulator, allVersions, context, 1).size());
            assertEquals(2, executor.executeSelect(transaction, reformulator, allVersions, context, 2).size());

            transaction.rollback();
            assertTrue(executor.executeAsk(transaction, reformulator, askPending, context));
            assertEquals(7, storedVersion(observer));

            markApproved(transaction);
            assertFalse(executor.executeAsk(transaction, reformulator, askPending, context));
            assertEquals(7, storedVersion(observer));
            transaction.commit();
            assertEquals(8, storedVersion(observer));
        }
    }

    @Test
    public void capsJdbcRowsBeforeExecutingSelect() throws Exception {
        try (Connection transaction = openConnection()) {
            transaction.setAutoCommit(false);
            var trackingConnection = (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                    new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                        Object result = invoke(transaction, method, args);
                        if (!method.getName().equals("createStatement")) return result;
                        var statement = (Statement) result;
                        return Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[]{Statement.class},
                                (ignored, operation, parameters) -> {
                                    if (operation.getName().equals("executeQuery")) {
                                        assertEquals(2, statement.getMaxRows());
                                        assertEquals(2, statement.getFetchSize());
                                    }
                                    return invoke(statement, operation, parameters);
                                });
                    });
            var allVersions = reformulator.getInputQueryFactory().createSelectQuery(SELECT_VERSION);
            assertEquals(2, executor.executeSelect(trackingConnection, reformulator, allVersions, context, 2).size());
            assertFalse(transaction.getAutoCommit());
            transaction.rollback();
        }
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    @Test
    public void guardedUpdateRejectsAChangeCommittedAfterAsk() throws Exception {
        try (Connection transaction = openConnection(); Connection concurrent = openConnection()) {
            transaction.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            transaction.setAutoCommit(false);
            int expectedVersion = readVersion(transaction);
            assertTrue(executor.executeAsk(transaction, reformulator, askPending, context));

            try (var statement = concurrent.createStatement()) {
                assertEquals(1, statement.executeUpdate("UPDATE " + table
                        + " SET version = version + 1 WHERE id = 1"));
            }
            try (var statement = transaction.prepareStatement("UPDATE " + table
                    + " SET status = 'APPROVED', version = version + 1"
                    + " WHERE id = ? AND version = ? AND status = 'PENDING'")) {
                statement.setInt(1, 1);
                statement.setInt(2, expectedVersion);
                assertEquals(0, statement.executeUpdate());
            }

            transaction.rollback();
            assertEquals(8, storedVersion(concurrent));
            assertEquals(8, readVersion(transaction));
            assertTrue(executor.executeAsk(transaction, reformulator, askPending, context));
        }
    }

    @Test
    public void backendDisconnectFailsAskWithTheJdbcCause() throws Exception {
        try (Connection transaction = openConnection(); Connection observer = openConnection()) {
            transaction.setAutoCommit(false);
            markApproved(transaction);

            int backendPid;
            try (var statement = transaction.createStatement(); var result = statement.executeQuery("SELECT pg_backend_pid()")) {
                assertTrue(result.next());
                backendPid = result.getInt(1);
            }
            try (var statement = observer.prepareStatement("SELECT pg_terminate_backend(?, 5000)")) {
                statement.setInt(1, backendPid);
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    assertTrue(result.getBoolean(1));
                }
            }

            var failure = assertThrows(OntopQueryEngineException.class,
                    () -> executor.executeAsk(transaction, reformulator, askPending, context));
            assertTrue("The JDBC failure must be retained", failure.getCause() instanceof SQLException);
            assertEquals(7, storedVersion(observer));
        }
    }

    @Test
    public void rejectsAutocommitAndClosedConnections() throws Exception {
        Connection closedConnection;
        try (Connection connection = openConnection()) {
            assertThrows(OntopConnectionException.class,
                    () -> executor.executeAsk(connection, reformulator, askPending, context));
            assertTrue(connection.getAutoCommit());
            closedConnection = connection;
        }
        assertThrows(OntopConnectionException.class,
                () -> executor.executeSelect(closedConnection, reformulator, selectVersion, context, 2));
    }

    private Connection openConnection() throws SQLException {
        return DriverManager.getConnection(properties.getProperty("jdbc.url"), properties.getProperty("jdbc.user"),
                properties.getProperty("jdbc.password"));
    }

    private int readVersion(Connection connection) throws OntopQueryEngineException {
        var rows = executor.executeSelect(connection, reformulator, selectVersion, context, 2);
        assertEquals(1, rows.size());
        return Integer.parseInt(rows.get(0).getConstant("version").getValue());
    }

    private int storedVersion(Connection connection) throws SQLException {
        try (var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT version FROM " + table + " WHERE id = 1")) {
            assertTrue(result.next());
            return result.getInt(1);
        }
    }

    private void markApproved(Connection connection) throws SQLException {
        try (var statement = connection.createStatement()) {
            assertEquals(1, statement.executeUpdate("UPDATE " + table
                    + " SET status = 'APPROVED', version = version + 1 WHERE id = 1"));
        }
    }
}
