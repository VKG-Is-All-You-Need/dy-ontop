package it.unibz.inf.ontop.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

final class WorkflowStore {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String ENQUEUE = "INSERT INTO dy_action.automation_run"
            + " (rule_name, rule_revision, source_execution_id, status)"
            + " SELECT r.rule_name, r.rule_revision, e.execution_id,"
            + " CASE WHEN COALESCE(a.order_id >= ?, ?::bigint IS NULL) THEN 'PENDING' ELSE 'SKIPPED' END"
            + " FROM dy_action.automation_rule r CROSS JOIN dy_action.execution e"
            + " JOIN dy_action.success_audit a ON e.execution_id = a.execution_id"
            + " WHERE r.rule_name = ? AND r.rule_revision = ? AND e.action_iri = ? AND e.action_version = ?"
            + " AND a.row_version IS NOT NULL AND a.recorded_at >= r.active_since"
            + " AND NOT EXISTS (SELECT 1 FROM dy_action.automation_run q WHERE q.rule_name = r.rule_name"
            + " AND q.rule_revision = r.rule_revision AND q.source_execution_id = e.execution_id)"
            + " ORDER BY a.recorded_at, e.execution_id LIMIT 64 ON CONFLICT DO NOTHING";
    private static final String CLAIM = "WITH next AS (SELECT source_execution_id FROM dy_action.automation_run"
            + " WHERE rule_name = ? AND rule_revision = ? AND due_at <= clock_timestamp()"
            + " AND status IN ('PENDING', 'RUNNING') ORDER BY due_at, source_execution_id LIMIT 1 FOR UPDATE SKIP LOCKED),"
            + " claimed AS (UPDATE dy_action.automation_run q SET status = 'RUNNING', attempt_count = attempt_count + 1,"
            + " lease_id = ?, due_at = clock_timestamp() + interval '1 minute' FROM next"
            + " WHERE q.rule_name = ? AND q.rule_revision = ? AND q.source_execution_id = next.source_execution_id"
            + " RETURNING q.source_execution_id, q.attempt_count)"
            + " SELECT c.source_execution_id, c.attempt_count, e.tenant_id, e.actor_id, a.target_key, a.row_version"
            + " FROM claimed c JOIN dy_action.execution e ON c.source_execution_id = e.execution_id"
            + " JOIN dy_action.success_audit a ON c.source_execution_id = a.execution_id";

    private final DataSource source;

    WorkflowStore(DataSource source) {
        this.source = source;
    }

    void checkSchema() throws SQLException {
        try (var connection = source.getConnection(); var statement = connection.createStatement()) {
            statement.execute("SELECT agent_revision FROM dy_action.agent_plan WHERE FALSE");
            statement.execute("SELECT active_since FROM dy_action.automation_rule WHERE FALSE");
            statement.execute("SELECT due_at, lease_id FROM dy_action.automation_run WHERE FALSE");
        }
    }

    void savePlan(ActionPrincipal principal, String name, String revision, UUID id, String key, long version) throws SQLException {
        try (var connection = source.getConnection(); var insert = connection.prepareStatement(
                "INSERT INTO dy_action.agent_plan (plan_id, tenant_id, actor_id, agent_name, agent_revision, target_key, reviewed_version)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)")) {
            insert.setObject(1, id);
            insert.setString(2, principal.getTenantId());
            insert.setString(3, principal.getActorId());
            insert.setString(4, name);
            insert.setString(5, revision);
            insert.setString(6, key);
            insert.setLong(7, version);
            insert.executeUpdate();
        }
    }

    Optional<ReviewedTarget> loadPlan(ActionPrincipal principal, String name, String revision, UUID id) throws SQLException {
        try (var connection = source.getConnection(); var select = connection.prepareStatement(
                "SELECT target_key, reviewed_version FROM dy_action.agent_plan WHERE plan_id = ? AND tenant_id = ?"
                        + " AND actor_id = ? AND agent_name = ? AND agent_revision = ?")) {
            select.setObject(1, id);
            select.setString(2, principal.getTenantId());
            select.setString(3, principal.getActorId());
            select.setString(4, name);
            select.setString(5, revision);
            try (var row = select.executeQuery()) {
                return row.next() ? Optional.of(new ReviewedTarget(row.getString(1), row.getLong(2))) : Optional.empty();
            }
        }
    }

    void activate(WorkflowConfiguration.Automation rule) throws SQLException {
        try (var connection = source.getConnection(); var insert = connection.prepareStatement(
                "INSERT INTO dy_action.automation_rule (rule_name, rule_revision) VALUES (?, ?) ON CONFLICT DO NOTHING")) {
            bindRule(insert, 1, rule);
            insert.executeUpdate();
        }
    }

    void enqueue(WorkflowConfiguration.Automation rule) throws SQLException {
        try (var connection = source.getConnection(); var insert = connection.prepareStatement(ENQUEUE)) {
            insert.setObject(1, rule.minimumPrimaryKey, Types.BIGINT);
            insert.setObject(2, rule.minimumPrimaryKey, Types.BIGINT);
            bindRule(insert, 3, rule);
            insert.setString(5, rule.source.type.getActionIri());
            insert.setString(6, rule.source.type.getActionVersion());
            insert.executeUpdate();
        }
    }

    Optional<Claim> claim(WorkflowConfiguration.Automation rule) throws SQLException {
        UUID lease = UUID.randomUUID();
        try (var connection = source.getConnection(); var select = connection.prepareStatement(CLAIM)) {
            bindRule(select, 1, rule);
            select.setObject(3, lease);
            bindRule(select, 4, rule);
            try (var row = select.executeQuery()) {
                return row.next() ? Optional.of(new Claim(lease, row.getObject(1, UUID.class), row.getInt(2),
                        row.getString(3), row.getString(4), row.getString(5), row.getLong(6))) : Optional.empty();
            }
        }
    }

    void finish(WorkflowConfiguration.Automation rule, Claim claim, String status, UUID effect, String error)
            throws SQLException {
        try (var connection = source.getConnection(); var update = connection.prepareStatement(
                "UPDATE dy_action.automation_run SET status = ?, effect_execution_id = ?, error_code = ?, lease_id = NULL,"
                        + " due_at = clock_timestamp() + interval '1 second' * attempt_count"
                        + " WHERE rule_name = ? AND rule_revision = ? AND source_execution_id = ? AND lease_id = ?")) {
            update.setString(1, status);
            update.setObject(2, effect, Types.OTHER);
            update.setString(3, error);
            bindRule(update, 4, rule);
            update.setObject(6, claim.sourceId);
            update.setObject(7, claim.leaseId);
            update.executeUpdate();
        }
    }

    ArrayNode history(ActionPrincipal principal, int limit) throws SQLException {
        try (var connection = source.getConnection(); var select = connection.prepareStatement(
                "SELECT q.rule_name, q.source_execution_id, q.effect_execution_id, q.status, q.error_code,"
                        + " q.attempt_count, q.recorded_at, e.target_iri FROM dy_action.automation_run q"
                        + " JOIN dy_action.execution e ON q.source_execution_id = e.execution_id"
                        + " WHERE e.tenant_id = ? AND (e.actor_id = ? OR ?)"
                        + " ORDER BY q.recorded_at DESC, q.source_execution_id DESC LIMIT ?")) {
            select.setString(1, principal.getTenantId());
            select.setString(2, principal.getActorId());
            select.setBoolean(3, principal.hasRole("action_auditor"));
            select.setInt(4, limit);
            var entries = JSON.createArrayNode();
            try (var rows = select.executeQuery()) {
                while (rows.next()) {
                    entries.addObject().put("automationApiName", rows.getString(1))
                            .put("sourceExecutionId", rows.getString(2)).put("effectExecutionId", rows.getString(3))
                            .put("status", rows.getString(4)).put("errorCode", rows.getString(5))
                            .put("attemptCount", rows.getInt(6))
                            .put("recordedAt", rows.getObject(7, OffsetDateTime.class).toInstant().toString())
                            .put("targetIri", rows.getString(8));
                }
            }
            return entries;
        }
    }

    private static void bindRule(PreparedStatement statement, int index, WorkflowConfiguration.Automation rule) throws SQLException {
        statement.setString(index, rule.name);
        statement.setString(index + 1, rule.revision);
    }

    static final class ReviewedTarget {
        final String key;
        final long version;

        ReviewedTarget(String key, long version) {
            this.key = key;
            this.version = version;
        }
    }

    static final class Claim {
        final UUID leaseId;
        final UUID sourceId;
        final int attempts;
        final String tenant;
        final String actor;
        final String key;
        final long version;

        Claim(UUID leaseId, UUID sourceId, int attempts, String tenant, String actor, String key, long version) {
            this.leaseId = leaseId;
            this.sourceId = sourceId;
            this.attempts = attempts;
            this.tenant = tenant;
            this.actor = actor;
            this.key = key;
            this.version = version;
        }
    }
}
