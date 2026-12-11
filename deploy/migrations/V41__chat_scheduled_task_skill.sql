-- 首次发布聊天定时任务技能，供现有管理端继续编辑、发布和按角色授权。
-- 使用一个事务语句，避免部署脚本中途退出留下部分授权。重跑不会恢复管理员已撤销的授权。
DO $install$
DECLARE
    code CONSTANT text := 'skill_0cca0fb2fdb8e9ed4c51af6d4544984e';
    actor CONSTANT text := 'migration-v41';
    installed_id bigint;
    operation record;
    endpoint_id bigint;
    bindings text[] := '{}';
BEGIN
    IF EXISTS (SELECT 1 FROM skill_definition_published
                WHERE skill_code = code AND revision = 1 AND published_by = actor) THEN
        RETURN;
    END IF;

    INSERT INTO sys_skill (skill_code, name, description, read_only, param_schema, status)
    VALUES (code, '聊天定时任务', '在聊天中安排未来执行的任务，查看和管理本人计划。',
            false, '{}'::jsonb, 'active')
    RETURNING id INTO installed_id;

    -- 迁移可能先于 Agent 首次启动。只预置绑定所需的授权主体，接口契约仍由业务注解生成。
    FOR operation IN SELECT * FROM (VALUES
        ('list',    '查看我的定时任务', 'read'),
        ('create',  '创建聊天定时任务', 'write'),
        ('update',  '修改聊天定时任务', 'write'),
        ('delete',  '删除聊天定时任务', 'write'),
        ('resolve', '登记定时任务核实结论', 'write')
    ) AS op(action, label, kind)
    LOOP
        INSERT INTO sys_api (endpoint_code, name, service, http_method, http_path, kind)
        VALUES ('scheduled-task.' || operation.action, operation.label, 'agent-service',
                'POST', '/scheduled-tasks/' || operation.action, operation.kind)
        ON CONFLICT DO NOTHING;
        SELECT id INTO STRICT endpoint_id FROM sys_api
         WHERE endpoint_code = 'scheduled-task.' || operation.action AND service = 'agent-service'
           AND upper(http_method) = 'POST' AND http_path = '/scheduled-tasks/' || operation.action
           AND kind = operation.kind;
        INSERT INTO skill_api (skill_id, api_id, approved, approved_by, approved_at)
        VALUES (installed_id, endpoint_id, true, actor, now());
        bindings := array_append(bindings, 'scheduled-task.' || operation.action);
    END LOOP;

    INSERT INTO skill_definition_draft
           (skill_code, name, description, content, when_to_use, when_not_to_use, examples, endpoint_codes, updated_by)
    SELECT skill_code, name, description,
           $steps$用户明确要求在未来执行任务时，调用 scheduled-task.create。将用户要做的事写成可独立执行的指令，补全“刚才那个科室”等已明确的上下文；相对日期以本次计划时间为基准。一次性时间传 at，周期传 Spring 六字段 cron。只给时分时安排最近一次未来时刻，默认 Asia/Shanghai。根据接口返回值回复实际下次执行时间、时区和任务内容。区分“已创建计划”和“已完成业务操作”。
查看计划时调用 scheduled-task.list。修改、暂停、恢复或删除前先列出本人计划并核对任务编号；有多个匹配项时请用户选择。调用 scheduled-task.update 时只传要改的字段，暂停和恢复使用 paused。明确要求删除时调用 scheduled-task.delete。
只有用户明确表示已在业务侧核实结果并要求结案时，才调用 scheduled-task.resolve，使用列表中的 lastRunId 和用户给出的核实结论。不要替用户推定结果或重放业务写操作。
任何计划写操作超时或回执未知时，先查看本人计划和执行记录核实。仍无法确认时，如实告知用户结果未知，不自动重发写请求。$steps$,
           '["安排一次性或周期性的未来任务","查看、改期、暂停、恢复或删除本人计划","用户核实了结果未知的执行并要求结案"]',
           '["立即查询或执行当前业务，用户没有要求定时","代其他用户管理任务"]',
           '["12:01 把 JVM 类加载资料发给我","每天早上 8 点汇总医生情况","把我的医生日报改为每周一早上 8 点","我有哪些定时任务？"]',
           to_json(bindings)::text, actor
      FROM sys_skill WHERE id = installed_id;

    INSERT INTO skill_definition_published
           (skill_code, revision, name, description, content, when_to_use, when_not_to_use, examples, published_by)
    SELECT skill_code, revision, name, description, content, when_to_use, when_not_to_use, examples, actor
      FROM skill_definition_draft WHERE skill_code = code;

    -- 管理员可在「角色授权」为其他角色授予或撤销此技能。
    INSERT INTO role_skill (role_id, skill_id, can_view)
    SELECT id, installed_id, true FROM sys_role WHERE role_code = 'admin';
END;
$install$;
