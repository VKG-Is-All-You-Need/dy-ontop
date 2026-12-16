package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.eclipse.rdf4j.model.IRI;
import org.eclipse.rdf4j.model.Literal;
import org.eclipse.rdf4j.model.vocabulary.XSD;

import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static it.unibz.inf.ontop.action.ActionExecutionException.Code.IDEMPOTENCY_CONFLICT;

final class ActionExecutionStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String RESERVE = "INSERT INTO dy_action.execution"
            + " (tenant_id, actor_id, action_iri, idempotency_key, execution_id, action_version, target_iri, request_digest)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
            + " ON CONFLICT (tenant_id, actor_id, action_iri, idempotency_key) DO NOTHING";
    private static final String RESULT_COLUMNS = "e.execution_id, e.action_iri, e.action_version, e.target_iri,"
            + " COALESCE(a.target_key, a.order_id::text) AS target_key, a.key_datatype, a.previous_version,"
            + " a.row_version, a.affected_rows";
    private static final String LOOKUP = "SELECT " + RESULT_COLUMNS + ", e.request_digest"
            + " FROM dy_action.execution e LEFT JOIN dy_action.success_audit a ON a.execution_id = e.execution_id"
            + " WHERE e.tenant_id = ? AND e.actor_id = ? AND e.action_iri = ? AND e.idempotency_key = ?";
    private static final String AUDIT = "INSERT INTO dy_action.success_audit"
            + " (execution_id, order_id, previous_version, row_version, target_key, key_datatype, affected_rows)"
            + " VALUES (?, ?, ?, ?, ?, ?, CAST(? AS jsonb))";
    private static final String ATTEMPT = "INSERT INTO dy_action.attempt"
            + " (attempt_id, tenant_id, actor_id, action_iri, action_version, target_iri, status, error_code)"
            + " VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
    private static final String HISTORY = "SELECT * FROM (SELECT " + RESULT_COLUMNS
            + ", e.tenant_id, e.actor_id, a.recorded_at, 'SUCCEEDED' AS status, NULL::text AS error_code"
            + " FROM dy_action.execution e JOIN dy_action.success_audit a ON a.execution_id = e.execution_id"
            + " UNION ALL SELECT attempt_id, action_iri, action_version, target_iri, NULL::text, NULL::text,"
            + " NULL::bigint, NULL::bigint, NULL::jsonb, tenant_id, actor_id, recorded_at, status, error_code"
            + " FROM dy_action.attempt) history WHERE tenant_id = ? AND (actor_id = ? OR ?)";

    private ActionExecutionStore() {
    }

    static boolean reserve(Connection connection, ActionPrincipal principal, ActionPlan.Definition definition, String key,
                           UUID executionId, String targetIri, byte[] digest) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(RESERVE)) {
            bindKey(statement, principal, definition.iri, key);
            statement.setObject(5, executionId);
            statement.setString(6, definition.version);
            statement.setString(7, targetIri);
            statement.setBytes(8, digest);
            return statement.executeUpdate() == 1;
        }
    }

    static ActionResult replay(Connection connection, ActionPrincipal principal, String actionIri, String key,
                               byte[] digest, byte[] legacyDigest) throws SQLException, ActionExecutionException {
        // At READ COMMITTED the separate lookup sees the transaction that the INSERT waited for.
        try (PreparedStatement statement = connection.prepareStatement(LOOKUP)) {
            bindKey(statement, principal, actionIri, key);
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("The committed Action execution record is missing");
                }
                byte[] stored = row.getBytes("request_digest");
                if (!MessageDigest.isEqual(digest, stored)
                        && (legacyDigest == null || !MessageDigest.isEqual(legacyDigest, stored))) {
                    throw new ActionExecutionException(IDEMPOTENCY_CONFLICT,
                            "The idempotency key already belongs to a different request");
                }
                return result(row);
            }
        }
    }

    static void auditSuccess(Connection connection, ActionResult result) throws SQLException {
        var key = result.getTargetKey();
        try (PreparedStatement statement = connection.prepareStatement(AUDIT)) {
            statement.setObject(1, result.getExecutionId());
            if (key instanceof Literal && XSD.INTEGER.equals(((Literal) key).getDatatype())) {
                statement.setLong(2, ((Literal) key).longValue());
            } else {
                statement.setNull(2, Types.BIGINT);
            }
            statement.setObject(3, result.getPreviousVersion(), Types.BIGINT);
            statement.setObject(4, result.getRowVersion(), Types.BIGINT);
            statement.setString(5, key.stringValue());
            statement.setString(6, key instanceof IRI ? "IRI" : ((Literal) key).getDatatype().stringValue());
            statement.setString(7, writeCounts(result.getAffectedRows()));
            if (statement.executeUpdate() != 1) {
                throw new SQLException("The Action must write exactly one success audit row");
            }
        }
    }

    static void auditAttempt(Connection connection, ActionPrincipal principal, String iri, String version,
                             String target, ActionExecutionException.Code code, String status) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(ATTEMPT)) {
            statement.setObject(1, UUID.randomUUID());
            statement.setString(2, principal.getTenantId());
            statement.setString(3, principal.getActorId());
            statement.setString(4, iri);
            statement.setString(5, version);
            statement.setString(6, target);
            statement.setString(7, status);
            statement.setString(8, code.name());
            statement.executeUpdate();
        }
    }

    static List<ActionHistoryEntry> history(Connection connection, ActionPrincipal principal, UUID id, int limit, int offset)
            throws SQLException {
        String tail = id == null ? " ORDER BY recorded_at DESC, execution_id DESC LIMIT ? OFFSET ?" : " AND execution_id = ?";
        try (PreparedStatement statement = connection.prepareStatement(HISTORY + tail)) {
            statement.setString(1, principal.getTenantId());
            statement.setString(2, principal.getActorId());
            statement.setBoolean(3, principal.hasRole("action_auditor"));
            if (id == null) {
                statement.setInt(4, limit);
                statement.setInt(5, offset);
            } else {
                statement.setObject(4, id);
            }
            try (ResultSet rows = statement.executeQuery()) {
                var entries = new ArrayList<ActionHistoryEntry>();
                while (rows.next()) {
                    String status = rows.getString("status");
                    entries.add(new ActionHistoryEntry(rows.getObject("execution_id", UUID.class),
                            rows.getString("action_iri"), rows.getString("action_version"), rows.getString("target_iri"),
                            rows.getString("actor_id"), status, rows.getString("error_code"),
                            rows.getObject("recorded_at", OffsetDateTime.class).toInstant(),
                            status.equals("SUCCEEDED") ? result(rows) : null));
                }
                return List.copyOf(entries);
            }
        }
    }

    private static ActionResult result(ResultSet row) throws SQLException {
        String lexical = row.getString("target_key");
        if (lexical == null) {
            throw new SQLException("The committed Action execution has no success receipt");
        }
        String datatype = row.getString("key_datatype");
        var key = "IRI".equals(datatype) ? ValueType.iri(lexical) : ValueType.RDF.createLiteral(lexical,
                datatype == null ? XSD.INTEGER : ValueType.iri(datatype));
        return new ActionResult(row.getObject("execution_id", UUID.class), row.getString("action_iri"),
                row.getString("action_version"), row.getString("target_iri"), key,
                row.getObject("previous_version", Long.class), row.getObject("row_version", Long.class),
                readCounts(row.getString("affected_rows")));
    }

    private static Map<String, Integer> readCounts(String counts) throws SQLException {
        try {
            return JSON.readValue(counts, new TypeReference<Map<String, Integer>>() { });
        } catch (JsonProcessingException e) {
            throw new SQLException("Invalid row counts in the Action receipt", e);
        }
    }

    private static String writeCounts(Map<String, Integer> counts) throws SQLException {
        try {
            return JSON.writeValueAsString(counts);
        } catch (JsonProcessingException e) {
            throw new SQLException("Could not serialize Action row counts", e);
        }
    }

    private static void bindKey(PreparedStatement statement, ActionPrincipal principal, String iri, String key)
            throws SQLException {
        statement.setString(1, principal.getTenantId());
        statement.setString(2, principal.getActorId());
        statement.setString(3, iri);
        statement.setString(4, key);
    }
}
