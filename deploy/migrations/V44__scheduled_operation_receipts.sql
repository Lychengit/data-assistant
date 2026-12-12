-- 同一个业务事务记录计划变化和用于核对本次写操作的凭据。
CREATE TABLE agent_scheduled_operation_receipt (
    owner_user_id VARCHAR(128) NOT NULL,
    operation_id VARCHAR(40) NOT NULL,
    endpoint_code VARCHAR(128) NOT NULL,
    target_id UUID NOT NULL,
    committed_at TIMESTAMPTZ NOT NULL DEFAULT clock_timestamp(),
    PRIMARY KEY (owner_user_id, operation_id)
);

INSERT INTO sys_api (endpoint_code,name,service,http_method,http_path,kind)
VALUES ('scheduled-task.receipt','核对定时任务管理回执','agent-service','POST','/scheduled-tasks/receipt','read')
ON CONFLICT DO NOTHING;

INSERT INTO skill_api (skill_id,api_id,approved,approved_by,approved_at)
SELECT s.id, new_api.id, approved.approved, approved.approved_by, approved.approved_at
FROM sys_skill s JOIN skill_api approved ON approved.skill_id=s.id AND approved.approved
JOIN sys_api history ON history.id=approved.api_id AND history.endpoint_code='scheduled-task.history'
  AND history.service='agent-service' AND history.enabled
JOIN sys_api new_api ON new_api.endpoint_code='scheduled-task.receipt' AND new_api.service='agent-service'
  AND new_api.http_method='POST' AND new_api.http_path='/scheduled-tasks/receipt' AND new_api.kind='read'
WHERE s.skill_code='skill_0cca0fb2fdb8e9ed4c51af6d4544984e'
ON CONFLICT DO NOTHING;

UPDATE skill_definition_draft d SET endpoint_codes=(d.endpoint_codes::jsonb || '["scheduled-task.receipt"]'::jsonb)::text
WHERE d.skill_code='skill_0cca0fb2fdb8e9ed4c51af6d4544984e'
  AND (d.endpoint_codes::jsonb) ? 'scheduled-task.history' AND NOT (d.endpoint_codes::jsonb ? 'scheduled-task.receipt')
  AND EXISTS (SELECT 1 FROM sys_skill s JOIN skill_api sa ON sa.skill_id=s.id AND sa.approved
      JOIN sys_api a ON a.id=sa.api_id AND a.endpoint_code='scheduled-task.receipt' WHERE s.skill_code=d.skill_code);
