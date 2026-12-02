-- 技能附件属于草稿和发布快照；对象由共享对象存储保存，不要求固定入口。
ALTER TABLE skill_definition_draft ADD COLUMN attachment_key TEXT;
ALTER TABLE skill_definition_draft ADD COLUMN attachment_name VARCHAR(255);
ALTER TABLE skill_definition_published ADD COLUMN attachment_key TEXT;
ALTER TABLE skill_definition_published ADD COLUMN attachment_name VARCHAR(255);
