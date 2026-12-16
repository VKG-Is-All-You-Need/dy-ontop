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
    order_id BIGINT NOT NULL,
    previous_version BIGINT NOT NULL CHECK (previous_version >= 0),
    row_version BIGINT NOT NULL CHECK (row_version = previous_version + 1),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT statement_timestamp()
);
