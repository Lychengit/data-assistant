-- 技能使用权限统一由 role_skill 授予，保留已发布技能及其角色和接口绑定。
ALTER TABLE sys_skill
    DROP COLUMN owner_type,
    DROP COLUMN owner_id;
