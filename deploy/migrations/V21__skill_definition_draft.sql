-- 管理员编辑的技能草稿；发布前不影响 sys_skill、技能授权或接口绑定。
CREATE TABLE skill_definition_draft (
    skill_code VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    description TEXT NOT NULL,
    content TEXT NOT NULL,
    when_to_use TEXT NOT NULL,
    when_not_to_use TEXT NOT NULL,
    examples TEXT NOT NULL,
    endpoint_codes TEXT NOT NULL,
    revision BIGINT NOT NULL DEFAULT 1,
    updated_by VARCHAR(64) NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
