-- 数据库技能的不可变发布快照；草稿更新不影响运行中的版本。
CREATE TABLE skill_definition_published (
    skill_code VARCHAR(64) NOT NULL,
    revision BIGINT NOT NULL,
    name VARCHAR(128) NOT NULL,
    description TEXT NOT NULL,
    content TEXT NOT NULL,
    when_to_use TEXT NOT NULL,
    when_not_to_use TEXT NOT NULL,
    examples TEXT NOT NULL,
    published_by VARCHAR(64) NOT NULL,
    published_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    PRIMARY KEY (skill_code, revision)
);
