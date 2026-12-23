-- 只退役由 V57 安装的专用技能，不为角色补授任何接口。保留发布历史供审计。
DO $retire$
DECLARE
    old_id bigint;
    affected bigint[];
BEGIN
    SELECT s.id INTO old_id FROM sys_skill s
    WHERE s.skill_code='skill_c1c32ea3816749349971ff597707da0e'
      AND EXISTS (SELECT 1 FROM skill_definition_published p
                  WHERE p.skill_code=s.skill_code AND p.published_by='migration-v57');
    IF old_id IS NOT NULL THEN
        SELECT array_agg(role_id) INTO affected FROM role_skill WHERE skill_id=old_id;
        IF affected IS NOT NULL THEN
            RAISE NOTICE 'Retiring analysis skill for role IDs %. No API grants copied.', affected;
        END IF;
        DELETE FROM role_skill WHERE skill_id=old_id;
        DELETE FROM skill_api WHERE skill_id=old_id;
        UPDATE sys_skill SET status='disabled', updated_at=now() WHERE id=old_id;
    END IF;
END;
$retire$;

UPDATE pending_confirm c SET status='expired'
FROM agent_analysis_export e
WHERE c.session_id=e.session_id AND c.turn_id=e.prompt_id
  AND c.action='doctor.export.upload' AND c.status='pending';
DROP TABLE agent_analysis_export;

-- 发布前复核本期使用的接口，重领时清空。无业务参数、脚本或结果。
ALTER TABLE agent_scheduled_run ADD COLUMN analysis_sources jsonb;

-- 正式附件只登记对象引用、归属和复核所需的契约版本，不保存查询或脚本。
ALTER TABLE artifact
    ADD COLUMN owner_user_id bigint,
    ADD COLUMN report_run_id uuid,
    ADD COLUMN source_versions jsonb;
CREATE INDEX artifact_chat_reports ON artifact(owner_user_id,session_id,turn_id)
    WHERE owner_user_id IS NOT NULL AND report_run_id IS NULL;
CREATE INDEX artifact_report_expiry ON artifact(expires_at) WHERE owner_user_id IS NOT NULL;
INSERT INTO artifact(artifact_id,owner_user_id,session_id,turn_id,name,locator,report_run_id)
SELECT artifact_id::text,owner_user_id,session_id,turn_id,artifact_name,'scheduled-reports/' || artifact_id,id
FROM agent_scheduled_run WHERE artifact_id IS NOT NULL;
