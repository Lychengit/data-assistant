CREATE TABLE agent_scheduled_task (
    id UUID PRIMARY KEY,
    owner_user_id VARCHAR(128) NOT NULL,
    session_id VARCHAR(128) NOT NULL,
    name TEXT NOT NULL,
    instruction TEXT NOT NULL,
    timezone TEXT NOT NULL,
    cron_expression TEXT,
    catch_up TEXT NOT NULL DEFAULT 'latest' CHECK (catch_up IN ('latest', 'all')),
    next_run_at TIMESTAMPTZ,
    paused BOOLEAN NOT NULL DEFAULT FALSE
);

CREATE INDEX agent_scheduled_task_due ON agent_scheduled_task(next_run_at) WHERE NOT paused;
CREATE INDEX agent_scheduled_task_owner ON agent_scheduled_task(owner_user_id);

-- Execution history survives removal of the schedule.
CREATE TABLE agent_scheduled_run (
    id UUID PRIMARY KEY,
    task_id UUID NOT NULL,
    owner_user_id VARCHAR(128) NOT NULL,
    session_id VARCHAR(128) NOT NULL,
    name TEXT NOT NULL,
    instruction TEXT NOT NULL,
    timezone TEXT NOT NULL,
    scheduled_at TIMESTAMPTZ NOT NULL,
    skipped_from TIMESTAMPTZ,
    once_only BOOLEAN NOT NULL,
    state TEXT NOT NULL CHECK (state IN (
        'queued', 'starting', 'running', 'awaiting_confirmation', 'succeeded',
        'failed', 'cancelled', 'timed_out', 'outcome_unknown', 'resolved'
    )),
    reason TEXT,
    ready_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    attempt INTEGER NOT NULL DEFAULT 0,
    recovery_count INTEGER NOT NULL DEFAULT 0,
    proof_hash VARCHAR(64),
    expires_at TIMESTAMPTZ,
    active_since TIMESTAMPTZ,
    deadline_at TIMESTAMPTZ,
    budget_ms BIGINT,
    used_ms BIGINT NOT NULL DEFAULT 0,
    started_at TIMESTAMPTZ,
    finished_at TIMESTAMPTZ,
    turn_id VARCHAR(128),
    confirm_id VARCHAR(128),
    confirm_summary TEXT,
    write_started BOOLEAN NOT NULL DEFAULT FALSE,
    write_attempted BOOLEAN NOT NULL DEFAULT FALSE,
    write_uncertain BOOLEAN NOT NULL DEFAULT FALSE,
    completion_observed BOOLEAN NOT NULL DEFAULT FALSE,
    artifact_id UUID,
    artifact_name TEXT,
    UNIQUE (task_id, scheduled_at)
);

CREATE INDEX agent_scheduled_run_queue ON agent_scheduled_run(ready_at, scheduled_at) WHERE state = 'queued';
CREATE INDEX agent_scheduled_run_expiry ON agent_scheduled_run(expires_at) WHERE state IN ('starting', 'running');
CREATE INDEX agent_scheduled_run_chat ON agent_scheduled_run(owner_user_id, session_id, scheduled_at);
CREATE INDEX agent_scheduled_run_task ON agent_scheduled_run(task_id, scheduled_at DESC);
