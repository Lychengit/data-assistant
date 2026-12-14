-- 系统功能只从角色功能表授权。普通角色技能和接口授权不包含内置管理入口。
CREATE TABLE role_feature (
    role_id bigint NOT NULL REFERENCES sys_role(id) ON DELETE CASCADE,
    feature_code varchar(64) NOT NULL CHECK (feature_code IN ('SCHEDULED_TASK','USER_MEMORY','PERSONAL_SKILL')),
    PRIMARY KEY(role_id,feature_code)
);
CREATE VIEW active_user_feature AS
    SELECT u.id AS user_id,u.username,f.feature_code
    FROM sys_user u
    JOIN sys_user_role ur ON ur.user_id=u.id
    JOIN role_feature f ON f.role_id=ur.role_id
    WHERE lower(u.status)='active';

-- 只预置内置管理技能和专属接口的身份、绑定。参数契约由 Agent 服务注解提供。
DO $install$
DECLARE
    builtin record;
    op record;
    installed_id bigint;
    endpoint_id bigint;
    bindings text[];
    actor CONSTANT text := 'migration-v51';
BEGIN
    FOR builtin IN SELECT * FROM (VALUES
      ('skill_7c710079d6d74a3489b21dc0c9dfd123','用户记忆管理','管理本人的长期偏好、工作摘要和待采纳建议。',
       'user-memory.', '/user-memory/',
       $instructions$用户查看记忆时调用 user-memory.list，按类型和关键词查询，结果不全时翻页。只有用户明确要求长期记住、纠正或忘记时才修改。先查同一主题的已有内容，区分长期偏好、特定场景和仅本次的例外。调用 user-memory.change 时选择 ADD、UPDATE、MERGE、DELETE 或 NO_CHANGE。修改、合并、删除前使用本人列表中的 id 和 revision，合并须列出全部目标。冲突时重新读取后判断，禁止覆盖不确定的内容。待采纳建议不作为已生效偏好。只在接口确认提交后报告成功。$instructions$,
       '["用户明确要求以后遵循、更新或忘记某项偏好","查看本人已保存的记忆"]',
       '["用户只对当前回答提出要求","用户没有要求保存的推断内容"]',
       '["以后统计报告都按自然月汇总","忘记我的报告格式偏好"]'),
      ('skill_a38236b4507d4a7ea4d4eb4a245da621','个人技能管理','从用户认可的对话流程创建、查询、修改、停用或删除本人的个人技能。',
       'personal-skill.', '/personal-skills/',
       $instructions$用户明确要求把已认可的工作流程保存为技能或 SOP 时，核实当前聊天中的真实步骤、所需输入、依赖、校验方式、异常处理和输出格式。缺少细节时回读获准访问的原话。先用 personal-skill.list 查询已有技能，避免同名重复。用户要求新建时调用 personal-skill.save 直接启用，编写可复用的步骤，不存账号、凭据、隐私样本或可执行脚本。依赖只列当前可用业务接口，不扩大权限。修改、启停和删除前取回 id、revision，删除使用 personal-skill.delete。明确操作成功后再告知用户。执行已保存技能时从 skill_details 读取步骤，按当前业务权限调用。$instructions$,
       '["把对话总结为个人技能或 SOP","查看、修改、启停或删除本人的个人技能"]',
       '["只需要执行已有个人技能","用户未要求创建或变更技能"]',
       '["把刚才的月报步骤保存为我的技能","停用我的月报技能"]')
    ) AS b(code,label,summary,prefix,base_path,steps,positive,negative,examples)
    LOOP
        INSERT INTO sys_skill(skill_code,name,description,read_only,param_schema,status)
        VALUES(builtin.code,builtin.label,builtin.summary,false,'{}'::jsonb,'active')
        RETURNING id INTO installed_id;
        bindings := '{}';
        FOR op IN SELECT * FROM (VALUES
            ('user-memory.','list','查看我的记忆','read'),
            ('user-memory.','change','更新我的记忆','write'),
            ('personal-skill.','list','查看我的个人技能','read'),
            ('personal-skill.','save','保存我的个人技能','write'),
            ('personal-skill.','delete','删除我的个人技能','write')
        ) AS o(prefix,action,label,kind) WHERE o.prefix=builtin.prefix
        LOOP
            INSERT INTO sys_api(endpoint_code,name,service,http_method,http_path,kind)
            VALUES(op.prefix || op.action,op.label,'agent-service','POST',builtin.base_path || op.action,op.kind)
            RETURNING id INTO endpoint_id;
            INSERT INTO skill_api(skill_id,api_id,approved,approved_by,approved_at)
            VALUES(installed_id,endpoint_id,true,actor,now());
            bindings := array_append(bindings,op.prefix || op.action);
        END LOOP;
        INSERT INTO skill_definition_draft
            (skill_code,name,description,content,when_to_use,when_not_to_use,examples,endpoint_codes,updated_by)
        VALUES(builtin.code,builtin.label,builtin.summary,builtin.steps,builtin.positive,builtin.negative,
               builtin.examples,to_json(bindings)::text,actor);
        INSERT INTO skill_definition_published
            (skill_code,revision,name,description,content,when_to_use,when_not_to_use,examples,published_by)
        SELECT skill_code,revision,name,description,content,when_to_use,when_not_to_use,examples,actor
        FROM skill_definition_draft WHERE skill_code=builtin.code;
    END LOOP;
END;
$install$;

-- 已应用的 V41 迁移有校验和，原脚本保持不变。移除其旧角色关系，初始化只给管理员功能权限。
DELETE FROM role_skill rs USING sys_skill s WHERE rs.skill_id=s.id
    AND s.skill_code='skill_0cca0fb2fdb8e9ed4c51af6d4544984e';
DELETE FROM role_api ra USING sys_api a WHERE ra.api_id=a.id AND a.endpoint_code LIKE 'scheduled-task.%';
DELETE FROM skill_api sa USING sys_api a,sys_skill s
WHERE sa.api_id=a.id AND sa.skill_id=s.id AND a.endpoint_code LIKE 'scheduled-task.%'
    AND s.skill_code <> 'skill_0cca0fb2fdb8e9ed4c51af6d4544984e';
INSERT INTO role_feature(role_id,feature_code)
SELECT r.id,f.code FROM sys_role r CROSS JOIN
    (VALUES('SCHEDULED_TASK'),('USER_MEMORY'),('PERSONAL_SKILL')) AS f(code)
WHERE r.role_code='admin';

ALTER TABLE agent_scheduled_task ADD COLUMN pause_reason text;
ALTER TABLE agent_scheduled_run ADD COLUMN revoked_at timestamptz;
ALTER TABLE agent_scheduled_run ADD COLUMN confirmation_released boolean NOT NULL DEFAULT false;
CREATE INDEX agent_scheduled_confirmation ON agent_scheduled_run(owner_user_id,session_id,confirm_id)
    WHERE confirm_id IS NOT NULL;
-- Agent 持有会话执行权后，先让 SDK 拒绝匹配的待确认调用，再清除平台快照。
CREATE INDEX agent_scheduled_pending_rejection ON agent_scheduled_run(revoked_at)
    WHERE revoked_at IS NOT NULL AND confirm_id IS NOT NULL AND NOT confirmation_released;

-- 删除角色授权和移除账号角色时均按剩余角色并集判断。按账号顺序加锁，避免并发撤销最后两个角色时漏停。
CREATE FUNCTION pause_unauthorized_plans(account_ids bigint[]) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    affected text[];
    explanation CONSTANT text := '创建者的定时任务权限已撤销';
BEGIN
    PERFORM id FROM sys_user WHERE id=ANY(account_ids) ORDER BY id FOR UPDATE;
    SELECT array_agg(u.username) INTO affected FROM sys_user u
      WHERE u.id=ANY(account_ids)
        AND NOT EXISTS (SELECT 1 FROM active_user_feature f WHERE f.user_id=u.id AND f.feature_code='SCHEDULED_TASK');
    IF affected IS NULL THEN RETURN; END IF;
    UPDATE agent_scheduled_task t SET paused=true,pause_reason=explanation,config_revision=config_revision+1,
        next_run_at=COALESCE(next_run_at,(SELECT max(r.scheduled_at) FROM agent_scheduled_run r WHERE r.task_id=t.id))
      WHERE t.owner_user_id=ANY(affected) AND t.pause_reason IS DISTINCT FROM explanation;
    -- 正在执行的轮次立即失去凭据，允许已发出的业务写请求回填实际结果。节点失联时由原恢复流程收尾。
    UPDATE agent_scheduled_run SET revoked_at=clock_timestamp(),proof_hash=NULL,reason=explanation,
        expires_at=CASE WHEN state IN ('starting','running') THEN clock_timestamp() END,
        finished_at=CASE WHEN state IN ('queued','awaiting_confirmation') THEN clock_timestamp() END,
        state=CASE WHEN state IN ('queued','awaiting_confirmation') THEN 'cancelled' ELSE state END
      WHERE owner_user_id=ANY(affected) AND revoked_at IS NULL
        AND state IN ('queued','awaiting_confirmation','starting','running');
END;
$$;

CREATE FUNCTION check_scheduled_feature_loss() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    IF TG_TABLE_NAME='role_feature' THEN
        IF OLD.feature_code='SCHEDULED_TASK' THEN
            PERFORM pause_unauthorized_plans(ARRAY(SELECT user_id FROM sys_user_role WHERE role_id=OLD.role_id));
        END IF;
    ELSIF TG_TABLE_NAME='sys_user_role' THEN
        PERFORM pause_unauthorized_plans(ARRAY[OLD.user_id]);
    ELSE
        PERFORM pause_unauthorized_plans(ARRAY[OLD.id]);
    END IF;
    RETURN OLD;
END;
$$;
CREATE TRIGGER scheduled_feature_loss AFTER DELETE OR UPDATE ON role_feature
    FOR EACH ROW EXECUTE FUNCTION check_scheduled_feature_loss();
CREATE TRIGGER scheduled_role_loss AFTER DELETE OR UPDATE ON sys_user_role
    FOR EACH ROW EXECUTE FUNCTION check_scheduled_feature_loss();
CREATE TRIGGER scheduled_user_disabled AFTER UPDATE OF status ON sys_user
    FOR EACH ROW WHEN (lower(OLD.status)='active' AND lower(NEW.status)<>'active')
    EXECUTE FUNCTION check_scheduled_feature_loss();
