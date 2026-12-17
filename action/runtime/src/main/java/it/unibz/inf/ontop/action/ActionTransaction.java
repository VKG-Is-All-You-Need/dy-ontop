package it.unibz.inf.ontop.action;

import it.unibz.inf.ontop.exception.OntopQueryEngineException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.EXECUTION_FAILED;
import static it.unibz.inf.ontop.action.ActionExecutionException.Code.OUTCOME_UNKNOWN;

final class ActionTransaction {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActionTransaction.class);

    interface Work<T> {
        T execute(Connection connection) throws SQLException, OntopQueryEngineException, ActionExecutionException;
    }

    private ActionTransaction() {
    }

    static <T> T run(DataSource source, Work<T> work) throws ActionExecutionException {
        T confirmed = null;
        boolean committed = false;
        try (Connection connection = source.getConnection()) {
            int originalIsolation = begin(connection);
            T result;
            try {
                result = work.execute(connection);
            } catch (ActionExecutionException failure) {
                rollback(connection, originalIsolation, failure);
                throw failure;
            } catch (SQLException | OntopQueryEngineException | RuntimeException e) {
                var failure = new ActionExecutionException(EXECUTION_FAILED, "Action execution failed", e);
                rollback(connection, originalIsolation, failure);
                throw failure;
            }
            try {
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                discard(connection, e);
                throw new ActionExecutionException(OUTCOME_UNKNOWN,
                        "Commit could not be confirmed. Retry with the same idempotency key", e);
            }
            confirmed = result;
            committed = true;
            restore(connection, originalIsolation);
            return result;
        } catch (SQLException | RuntimeException e) {
            if (committed) {
                LOGGER.warn("Connection cleanup failed after committing an Action transaction");
                return confirmed;
            }
            throw new ActionExecutionException(EXECUTION_FAILED, "Could not open an Action transaction", e);
        }
    }

    private static int begin(Connection connection) throws SQLException {
        try {
            if (!connection.getAutoCommit()) {
                throw new SQLException("The Action data source must provide clean connections with autocommit enabled");
            }
            int isolation = connection.getTransactionIsolation();
            if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            }
            connection.setAutoCommit(false);
            return isolation;
        } catch (SQLException | RuntimeException e) {
            discard(connection, e);
            throw e;
        }
    }

    private static void rollback(Connection connection, int isolation, Exception failure) {
        try {
            connection.rollback();
        } catch (SQLException | RuntimeException e) {
            failure.addSuppressed(e);
            discard(connection, e);
            return;
        }
        try {
            restore(connection, isolation);
        } catch (SQLException | RuntimeException e) {
            failure.addSuppressed(e);
        }
    }

    private static void restore(Connection connection, int isolation) throws SQLException {
        try {
            connection.setAutoCommit(true);
            if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
                connection.setTransactionIsolation(isolation);
            }
        } catch (SQLException | RuntimeException e) {
            discard(connection, e);
            throw e;
        }
    }

    private static void discard(Connection connection, Exception failure) {
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            if (failure != e) {
                failure.addSuppressed(e);
            }
        }
    }
}
