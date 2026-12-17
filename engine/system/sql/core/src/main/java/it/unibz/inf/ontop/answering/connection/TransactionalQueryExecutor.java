package it.unibz.inf.ontop.answering.connection;

import com.google.common.collect.ImmutableList;
import com.google.inject.Inject;
import it.unibz.inf.ontop.answering.connection.impl.SQLQuestStatement;
import it.unibz.inf.ontop.answering.logging.QueryLogger;
import it.unibz.inf.ontop.answering.reformulation.QueryReformulator;
import it.unibz.inf.ontop.evaluator.QueryContext;
import it.unibz.inf.ontop.exception.OntopConnectionException;
import it.unibz.inf.ontop.exception.OntopQueryAnsweringException;
import it.unibz.inf.ontop.injection.OntopSystemSQLSettings;
import it.unibz.inf.ontop.model.term.TermFactory;
import it.unibz.inf.ontop.query.AskQuery;
import it.unibz.inf.ontop.query.KGQuery;
import it.unibz.inf.ontop.query.SelectQuery;
import it.unibz.inf.ontop.query.resultset.BooleanResultSet;
import it.unibz.inf.ontop.query.resultset.OntopBindingSet;
import it.unibz.inf.ontop.query.resultset.TupleResultSet;
import it.unibz.inf.ontop.substitution.SubstitutionFactory;
import org.apache.commons.rdf.api.RDF;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Evaluates Ontop queries synchronously on a caller-owned JDBC transaction.
 * The caller must supply a connection for the reformulator's data source with autocommit disabled.
 * Each call closes its query resources. The caller serializes operations on the connection and owns its
 * lifecycle, including commit and rollback.
 */
public final class TransactionalQueryExecutor {
    private final OntopSystemSQLSettings settings;
    private final TermFactory termFactory;
    private final RDF rdfFactory;
    private final SubstitutionFactory substitutionFactory;

    @Inject
    private TransactionalQueryExecutor(OntopSystemSQLSettings settings, TermFactory termFactory,
                                       RDF rdfFactory, SubstitutionFactory substitutionFactory) {
        this.settings = settings;
        this.termFactory = termFactory;
        this.rdfFactory = rdfFactory;
        this.substitutionFactory = substitutionFactory;
    }

    /**
     * Materializes at most {@code maxRows} RDF solutions. Use a cap of two to test for a unique solution.
     */
    public ImmutableList<OntopBindingSet> executeSelect(Connection connection, QueryReformulator reformulator,
                                                       SelectQuery select, QueryContext context, int maxRows)
            throws OntopConnectionException, OntopQueryAnsweringException {
        if (maxRows < 1) {
            throw new IllegalArgumentException("maxRows must be positive");
        }

        try (Statement jdbcStatement = openJdbcStatement(connection)) {
            jdbcStatement.setMaxRows(maxRows);
            SQLQuestStatement statement = createQueryStatement(jdbcStatement, reformulator, maxRows);
            QueryLogger logger = createLogger(reformulator, select, context);
            var executableQuery = reformulator.reformulateIntoNativeQuery(select, context, logger, false);
            try (TupleResultSet result = statement.executeSelectQuery(executableQuery, logger)) {
                ImmutableList.Builder<OntopBindingSet> rows = ImmutableList.builder();
                for (int row = 0; row < maxRows && result.hasNext(); row++) {
                    rows.add(result.next());
                }
                return rows.build();
            }
        } catch (SQLException e) {
            throw new OntopConnectionException(e);
        }
    }

    public boolean executeAsk(Connection connection, QueryReformulator reformulator, AskQuery ask, QueryContext context)
            throws OntopConnectionException, OntopQueryAnsweringException {
        try (Statement jdbcStatement = openJdbcStatement(connection)) {
            SQLQuestStatement statement = createQueryStatement(jdbcStatement, reformulator, 0);
            QueryLogger logger = createLogger(reformulator, ask, context);
            var executableQuery = reformulator.reformulateIntoNativeQuery(ask, context, logger, false);
            try (BooleanResultSet result = statement.executeBooleanQuery(executableQuery, logger)) {
                return result.getValue();
            }
        } catch (SQLException e) {
            throw new OntopConnectionException(e);
        }
    }

    private static Statement openJdbcStatement(Connection connection) throws SQLException, OntopConnectionException {
        if (connection.isClosed()) {
            throw new OntopConnectionException("The transaction's JDBC connection is closed");
        }
        if (connection.getAutoCommit()) {
            throw new OntopConnectionException("Transactional queries require autocommit to be disabled");
        }
        return connection.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY);
    }

    private SQLQuestStatement createQueryStatement(Statement statement, QueryReformulator reformulator, int maxRows)
            throws SQLException {
        int fetchSize = settings.getFetchSize();
        if (fetchSize > 0) {
            statement.setFetchSize(maxRows > 0 ? Math.min(fetchSize, maxRows) : fetchSize);
        }
        int timeout = settings.getDefaultQueryTimeout().orElse(0);
        if (timeout > 0) {
            statement.setQueryTimeout(timeout);
        }
        return new SQLQuestStatement(reformulator, statement, Statement::close, termFactory, rdfFactory,
                substitutionFactory, settings);
    }

    private static QueryLogger createLogger(QueryReformulator reformulator, KGQuery<?> query, QueryContext context) {
        QueryLogger logger = reformulator.getQueryLoggerFactory().create(context);
        logger.setSparqlQuery(query.getOriginalString());
        return logger;
    }
}
