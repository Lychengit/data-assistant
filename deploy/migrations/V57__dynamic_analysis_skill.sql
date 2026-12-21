-- 开启分析工具不改变已有角色的权限。通过管理端的普通技能授权单独开放。
DO $install$
DECLARE
    code CONSTANT text := 'skill_c1c32ea3816749349971ff597707da0e';
    actor CONSTANT text := 'migration-v57';
    installed_id bigint;
    bindings text[];
BEGIN
    IF EXISTS (SELECT 1 FROM sys_skill WHERE skill_code = code) THEN
        RETURN;
    END IF;

    INSERT INTO sys_skill (skill_code, name, description, read_only, param_schema, status)
    VALUES (code, '临时数据分析', '对已授权的演示数据做多期比较、自定义分组和统计分析。',
            true, '{}'::jsonb, 'active')
    RETURNING id INTO installed_id;

    -- 只绑定已登记的演示只读接口。缺少接口时不补造业务路由，不改变接口启停状态。
    WITH approved AS (
        INSERT INTO skill_api (skill_id, api_id, approved, approved_by, approved_at)
        SELECT installed_id, id, true, actor, now()
          FROM sys_api
         WHERE service = 'interface-doctor' AND kind = 'read'
           AND endpoint_code IN ('doctor.list', 'doctor.performance')
        RETURNING api_id
    )
    SELECT ARRAY(SELECT a.endpoint_code FROM approved b JOIN sys_api a ON a.id = b.api_id ORDER BY a.endpoint_code)
      INTO bindings;

    INSERT INTO skill_definition_draft
           (skill_code, name, description, content, when_to_use, when_not_to_use, examples, endpoint_codes, updated_by)
    SELECT skill_code, name, description,
           '先核对当前要求和时间口径。用 interface_details 读取所需接口，按需选列。通过 analyze_data 一次声明输入并提交 Python 脚本。仅在同一任务修正脚本时复用输入，追问时重新取数。注明本批记录范围和截断情况。工具不可用时如实说明。只有用户明确要求 Excel 时才生成文件并请求上传确认。',
           '["多期比较、自定义筛选或分组计算"]', '["单次简单查询","执行既有固定报表"]',
           '["比较两个月门诊人次下降超过三成的医生人数"]',
           to_json(bindings)::text, actor
      FROM sys_skill WHERE id = installed_id;

    INSERT INTO skill_definition_published
           (skill_code, revision, name, description, content, when_to_use, when_not_to_use, examples, published_by)
    SELECT skill_code, revision, name, description, content, when_to_use, when_not_to_use, examples, actor
      FROM skill_definition_draft WHERE skill_code = code;
END;
$install$;
