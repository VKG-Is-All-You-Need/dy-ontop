package it.unibz.inf.ontop.action;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.UUID;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.IDEMPOTENCY_CONFLICT;

final class OrderApprovalExecutionStore {
    private static final String RESERVE = "INSERT INTO dy_action.execution"
            + " (tenant_id, actor_id, action_iri, idempotency_key, execution_id, action_version, target_iri, request_digest)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT (tenant_id, actor_id, action_iri, idempotency_key) DO NOTHING";

    private static final String LOOKUP = "SELECT e.execution_id, e.request_digest, a.order_id, a.row_version"
            + " FROM dy_action.execution e LEFT JOIN dy_action.success_audit a ON a.execution_id = e.execution_id"
            + " WHERE e.tenant_id = ? AND e.actor_id = ? AND e.action_iri = ? AND e.idempotency_key = ?";

    private static final String AUDIT = "INSERT INTO dy_action.success_audit"
            + " (execution_id, order_id, previous_version, row_version) VALUES (?, ?, ?, ?)";

    private OrderApprovalExecutionStore() {
    }

    static boolean reserve(Connection connection, ActionPrincipal principal, String key, UUID executionId,
                           String targetIri, byte[] digest) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(RESERVE)) {
            bindKey(statement, principal, key);
            statement.setObject(5, executionId);
            statement.setString(6, OrderApprovalAction.VERSION);
            statement.setString(7, targetIri);
            statement.setBytes(8, digest);
            return statement.executeUpdate() == 1;
        }
    }

    static OrderApprovalResult replay(Connection connection, ActionPrincipal principal, String key, byte[] digest)
            throws SQLException, ActionExecutionException {
        // At READ COMMITTED this statement can see the winner that the INSERT waited for.
        try (PreparedStatement statement = connection.prepareStatement(LOOKUP)) {
            bindKey(statement, principal, key);
            try (var row = statement.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("The committed Action execution record is missing");
                }
                if (!MessageDigest.isEqual(digest, row.getBytes("request_digest"))) {
                    throw new ActionExecutionException(IDEMPOTENCY_CONFLICT,
                            "The idempotency key already belongs to a different request");
                }
                Long orderId = row.getObject("order_id", Long.class);
                if (orderId == null) {
                    throw new SQLException("The committed Action execution has no success audit");
                }
                return new OrderApprovalResult(row.getObject("execution_id", UUID.class), orderId,
                        row.getLong("row_version"));
            }
        }
    }

    static void auditSuccess(Connection connection, OrderApprovalResult result, long previousVersion)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(AUDIT)) {
            statement.setObject(1, result.getExecutionId());
            statement.setLong(2, result.getOrderId());
            statement.setLong(3, previousVersion);
            statement.setLong(4, result.getRowVersion());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("The Action must write exactly one success audit row");
            }
        }
    }

    private static void bindKey(PreparedStatement statement, ActionPrincipal principal, String key)
            throws SQLException {
        statement.setString(1, principal.getTenantId());
        statement.setString(2, principal.getActorId());
        statement.setString(3, OrderApprovalAction.ACTION_IRI);
        statement.setString(4, key);
    }
}
