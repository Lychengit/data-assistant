-- PostgreSQL 是跨节点的权威来源。使用稳定账号主键，避免登录名重用时继承个人内容。
CREATE TABLE agent_memory_setting (
    user_id bigint PRIMARY KEY REFERENCES sys_user(id) ON DELETE CASCADE,
    memory_enabled boolean NOT NULL DEFAULT true,
    auto_learn boolean NOT NULL DEFAULT false,
    revision bigint NOT NULL DEFAULT 1,
    cleared_at timestamptz
);

CREATE TABLE agent_memory_session (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    session_id text NOT NULL,
    temporary boolean NOT NULL DEFAULT false,
    current_turn text,
    used_skill text,
    index_watermark bigint NOT NULL DEFAULT -1,
    PRIMARY KEY (user_id, session_id)
);

-- 来源只存本人会话与稳定轮次的引用。清除正文后，撤回标记仍阻止旧索引或在途总结重新召回。
CREATE TABLE agent_memory_entry (
    id text PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    kind text NOT NULL CHECK (kind IN ('preference','work','suggestion')),
    title text NOT NULL,
    content text NOT NULL,
    scope text NOT NULL DEFAULT '',
    enabled boolean NOT NULL DEFAULT true,
    pinned boolean NOT NULL DEFAULT false,
    revision bigint NOT NULL DEFAULT 1,
    sources jsonb NOT NULL DEFAULT '[]'::jsonb,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    last_activity timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX agent_memory_owner ON agent_memory_entry(user_id,kind,updated_at DESC);
CREATE INDEX agent_memory_sources ON agent_memory_entry USING gin(sources jsonb_path_ops);
CREATE UNIQUE INDEX agent_memory_pending ON agent_memory_entry(user_id,scope,md5(content)) WHERE kind='suggestion';

-- 独立于角色技能及其接口授权。revision 只用于并发控制，不保存历史版本。
CREATE TABLE agent_personal_skill (
    id text PRIMARY KEY,
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    skill_code text NOT NULL UNIQUE,
    name text NOT NULL,
    description text NOT NULL,
    content text NOT NULL,
    when_to_use jsonb NOT NULL,
    when_not_to_use jsonb NOT NULL,
    examples jsonb NOT NULL,
    endpoint_codes jsonb NOT NULL,
    sources jsonb NOT NULL,
    enabled boolean NOT NULL DEFAULT true,
    revision bigint NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE UNIQUE INDEX agent_personal_skill_name ON agent_personal_skill(user_id,lower(name));
CREATE INDEX agent_personal_skill_owner ON agent_personal_skill(user_id,updated_at DESC);

-- 仅包含可见消息，索引可从原生日志重建。检索后再按原始编号读取和核对。
CREATE TABLE agent_message_index (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    session_id text NOT NULL,
    message_id text NOT NULL,
    turn_id text NOT NULL,
    role text NOT NULL,
    body text NOT NULL,
    at_ms bigint NOT NULL,
    PRIMARY KEY (user_id,session_id,message_id)
);
CREATE INDEX agent_message_visible ON agent_message_index(user_id,at_ms DESC);
CREATE INDEX agent_message_text ON agent_message_index USING gin(lower(body) gin_trgm_ops);

-- 按轮登记是否允许跨会话使用与增量提炼。领取超时可重试，提交需核对领取批次及本人设置版本。
CREATE TABLE agent_memory_turn (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    session_id text NOT NULL,
    turn_id text NOT NULL,
    private_turn boolean NOT NULL DEFAULT false,
    withdrawn boolean NOT NULL DEFAULT false,
    visible_chars integer NOT NULL DEFAULT 0,
    learning boolean NOT NULL DEFAULT false,
    finished_at timestamptz,
    started_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (user_id,session_id,turn_id)
);
CREATE TABLE agent_memory_process (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    session_id text NOT NULL,
    ready_at timestamptz NOT NULL,
    claim text,
    lease_until timestamptz,
    attempts int NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id,session_id)
);
CREATE INDEX agent_memory_ready ON agent_memory_process(ready_at);
CREATE TABLE agent_memory_usage (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    usage_day date NOT NULL,
    requests int NOT NULL DEFAULT 0,
    reserved_tokens int NOT NULL DEFAULT 0,
    PRIMARY KEY (user_id,usage_day)
);

-- 撤销最后一项记忆授权时就作废在途批次。即使模型返回前又重新授权，也不能复活旧批次。
CREATE FUNCTION stop_unauthorized_learning() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE candidates bigint[];
BEGIN
    IF TG_TABLE_NAME='role_feature' THEN
        IF OLD.feature_code!='USER_MEMORY' THEN RETURN OLD; END IF;
        candidates:=ARRAY(SELECT user_id FROM sys_user_role WHERE role_id=OLD.role_id);
    ELSIF TG_TABLE_NAME='sys_user_role' THEN
        candidates:=ARRAY[OLD.user_id];
    ELSE
        candidates:=ARRAY[OLD.id];
    END IF;
    WITH stopped AS (
        UPDATE agent_memory_setting m SET revision=revision+1
         WHERE user_id=ANY(candidates) AND NOT EXISTS (
            SELECT 1 FROM active_user_feature f WHERE f.user_id=m.user_id AND f.feature_code='USER_MEMORY')
        RETURNING user_id
    ) SELECT array_agg(user_id) INTO candidates FROM stopped;
    UPDATE agent_memory_turn SET learning=false WHERE user_id=ANY(candidates) AND learning;
    DELETE FROM agent_memory_process WHERE user_id=ANY(candidates);
    RETURN OLD;
END;
$$;
CREATE TRIGGER memory_feature_loss AFTER DELETE OR UPDATE ON role_feature
    FOR EACH ROW EXECUTE FUNCTION stop_unauthorized_learning();
CREATE TRIGGER memory_role_loss AFTER DELETE OR UPDATE ON sys_user_role
    FOR EACH ROW EXECUTE FUNCTION stop_unauthorized_learning();
CREATE TRIGGER memory_user_disabled AFTER UPDATE OF status ON sys_user
    FOR EACH ROW WHEN (lower(OLD.status)='active' AND lower(NEW.status)<>'active')
    EXECUTE FUNCTION stop_unauthorized_learning();
