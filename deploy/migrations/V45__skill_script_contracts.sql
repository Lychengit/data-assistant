-- 历史附件的入口在再次发布时回填，旧版本仍可按权限读取。
ALTER TABLE skill_definition_draft ADD COLUMN script_contract TEXT;
ALTER TABLE skill_definition_published ADD COLUMN script_contract TEXT;
