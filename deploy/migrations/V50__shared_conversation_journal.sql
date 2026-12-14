-- AgentScope 2.1 原生日志在 agentscope_store 中使用较长的事件键。
ALTER TABLE agentscope_store ALTER COLUMN item_key TYPE VARCHAR(2048);

-- 2.1 JDBC 建表校验包含 snapshots。建表不会为一次性脚本开启快照。
CREATE TABLE IF NOT EXISTS agentscope_snapshots (
    snapshot_id VARCHAR(512) PRIMARY KEY,
    data BYTEA NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
);

-- 会话 UUID 与不可复用的账号主键绑定。注销后同名账号不得读取原会话。
CREATE TABLE IF NOT EXISTS agent_session_owner (
    session_id VARCHAR(64) PRIMARY KEY,
    user_id BIGINT NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    import_pending BOOLEAN NOT NULL DEFAULT FALSE
);
CREATE INDEX IF NOT EXISTS ix_session_owner_user ON agent_session_owner(user_id);

-- 只处理 2.0 会话档案。槽位转义规则和 PlatformAgentStateStore 一致。
-- 同名重新开户时只接管本账号创建之后建立的会话，不确定归属的原数据留在原表。
WITH accounts AS (
    SELECT id, created_at,
           replace(replace(replace(username, '%', '%25'), '/', '%2F'), chr(92), '%5C') || ':' AS prefix
      FROM sys_user
)
INSERT INTO agent_session_owner(session_id, user_id, import_pending)
SELECT substring(s.session_id FROM length(a.prefix) + 1), a.id,
       EXISTS (SELECT 1 FROM agentscope_sessions old
               WHERE old.session_id = s.session_id AND old.state_key = 'agent_state')
  FROM agentscope_sessions s
  JOIN accounts a ON left(s.session_id, length(a.prefix)) = a.prefix
 WHERE s.state_key = 'platform_session' AND s.item_index = 0
   AND s.created_at >= a.created_at
   AND substring(s.session_id FROM length(a.prefix) + 1) ~ '^[a-fA-F0-9-]{36}$'
ON CONFLICT (session_id) DO NOTHING;
