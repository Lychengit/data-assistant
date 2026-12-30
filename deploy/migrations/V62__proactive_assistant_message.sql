-- 投递意图与去重记录；聊天原文以 AgentScope 原生日志为准。
CREATE TABLE agent_proactive_message (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id uuid NOT NULL UNIQUE,
    source varchar(128) NOT NULL,
    request_id varchar(128) NOT NULL,
    owner_user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    session_id varchar(64) NOT NULL,
    content text NOT NULL,
    state varchar(16) NOT NULL DEFAULT 'waiting' CHECK (state IN ('waiting','processing','delivered','failed')),
    attempt bigint NOT NULL DEFAULT 0,
    available_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    lease_until timestamptz,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    delivered_at timestamptz,
    reason text,
    UNIQUE (source, request_id)
);
CREATE INDEX agent_proactive_ready ON agent_proactive_message(state, available_at, id);
CREATE INDEX agent_proactive_session_order ON agent_proactive_message(owner_user_id, session_id, id);
