CREATE TABLE dy_action.agent_plan (
    plan_id UUID PRIMARY KEY,
    tenant_id VARCHAR(128) NOT NULL,
    actor_id VARCHAR(128) NOT NULL,
    agent_name TEXT NOT NULL,
    agent_revision TEXT NOT NULL,
    target_key TEXT NOT NULL,
    reviewed_version BIGINT NOT NULL CHECK (reviewed_version >= 0),
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE dy_action.automation_rule (
    rule_name TEXT NOT NULL,
    rule_revision TEXT NOT NULL,
    active_since TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (rule_name, rule_revision)
);

CREATE TABLE dy_action.automation_run (
    rule_name TEXT NOT NULL,
    rule_revision TEXT NOT NULL,
    source_execution_id UUID NOT NULL REFERENCES dy_action.success_audit (execution_id),
    status TEXT NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'SKIPPED', 'SUCCEEDED', 'FAILED', 'OUTCOME_UNKNOWN')),
    attempt_count INTEGER NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    lease_id UUID,
    due_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    effect_execution_id UUID REFERENCES dy_action.success_audit (execution_id),
    error_code TEXT,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (rule_name, rule_revision, source_execution_id),
    FOREIGN KEY (rule_name, rule_revision) REFERENCES dy_action.automation_rule (rule_name, rule_revision),
    CHECK ((lease_id IS NOT NULL) = (status = 'RUNNING')),
    CHECK ((effect_execution_id IS NOT NULL) = (status = 'SUCCEEDED'))
);

CREATE INDEX automation_run_due ON dy_action.automation_run (rule_name, rule_revision, due_at)
    WHERE status IN ('PENDING', 'RUNNING');
CREATE INDEX workflow_source_time ON dy_action.success_audit (recorded_at, execution_id);
