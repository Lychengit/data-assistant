-- 成功提炼后才允许把原始用户轮次作为后续识别重复工作的线索。
ALTER TABLE agent_memory_turn ADD COLUMN learned_at timestamptz;
CREATE INDEX agent_memory_learned ON agent_memory_turn(user_id,learned_at DESC) WHERE learned_at IS NOT NULL;
ALTER TABLE agent_memory_process ADD COLUMN failure_type varchar(100);
ALTER TABLE agent_personal_skill ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();
ALTER TABLE agent_memory_entry ADD COLUMN created_at timestamptz NOT NULL DEFAULT now();

-- 忽略建议后不保留建议正文。按账号和内容摘要排除重复提示，用户清空记忆时一起移除。
CREATE TABLE agent_memory_dismissal (
    user_id bigint NOT NULL REFERENCES sys_user(id) ON DELETE CASCADE,
    fingerprint text NOT NULL,
    PRIMARY KEY(user_id,fingerprint)
);
