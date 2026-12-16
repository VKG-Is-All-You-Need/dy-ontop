CREATE SCHEMA dy_action;

CREATE TABLE dy_action.execution (
    execution_id UUID PRIMARY KEY,
    tenant_id VARCHAR(128) NOT NULL,
    actor_id VARCHAR(128) NOT NULL,
    action_iri TEXT NOT NULL,
    action_version TEXT NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    target_iri TEXT NOT NULL,
    request_digest BYTEA NOT NULL CHECK (octet_length(request_digest) = 32),
    UNIQUE (tenant_id, actor_id, action_iri, idempotency_key)
);

CREATE TABLE dy_action.success_audit (
    execution_id UUID PRIMARY KEY REFERENCES dy_action.execution (execution_id),
    order_id BIGINT,
    previous_version BIGINT CHECK (previous_version >= 0),
    row_version BIGINT CHECK (row_version = previous_version + 1),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp(),
    target_key TEXT,
    key_datatype TEXT,
    affected_rows JSONB NOT NULL DEFAULT '{}',
    CHECK ((target_key IS NULL) = (key_datatype IS NULL))
);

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
