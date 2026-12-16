ALTER TABLE dy_action.success_audit
    ALTER COLUMN order_id DROP NOT NULL,
    ALTER COLUMN previous_version DROP NOT NULL,
    ALTER COLUMN row_version DROP NOT NULL,
    ADD COLUMN target_key TEXT,
    ADD COLUMN key_datatype TEXT,
    ADD COLUMN affected_rows JSONB NOT NULL DEFAULT '{}',
    ADD CHECK ((target_key IS NULL) = (key_datatype IS NULL));

CREATE TABLE dy_action.attempt (
    attempt_id UUID PRIMARY KEY,
    tenant_id VARCHAR(128) NOT NULL,
    actor_id VARCHAR(128) NOT NULL,
    action_iri TEXT NOT NULL,
    action_version TEXT NOT NULL,
    target_iri TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('REJECTED', 'FAILED', 'OUTCOME_UNKNOWN')),
    error_code TEXT NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp()
);

CREATE INDEX execution_history_scope ON dy_action.execution (tenant_id, actor_id);
CREATE INDEX attempt_history_scope ON dy_action.attempt (tenant_id, actor_id, recorded_at DESC);
