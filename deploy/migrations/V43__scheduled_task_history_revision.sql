-- 旧运行记录保留未知修订。迁移后每个执行期次保存当时的计划修订。
ALTER TABLE agent_scheduled_task ADD COLUMN config_revision BIGINT NOT NULL DEFAULT 1;
ALTER TABLE agent_scheduled_run ADD COLUMN config_revision BIGINT;
CREATE INDEX agent_scheduled_run_owner_history ON agent_scheduled_run(owner_user_id, scheduled_at DESC, id DESC);

INSERT INTO sys_api (endpoint_code, name, service, http_method, http_path, kind)
VALUES ('scheduled-task.history', '查看定时任务执行记录', 'agent-service', 'POST', '/scheduled-tasks/history', 'read')
ON CONFLICT DO NOTHING;

-- 新入口只给已有计划列表权限的原技能。沿用其角色关系及审批信息。
INSERT INTO skill_api (skill_id, api_id, approved, approved_by, approved_at)
SELECT s.id, history.id, previous.approved, previous.approved_by, previous.approved_at
FROM sys_skill s
JOIN skill_api previous ON previous.skill_id = s.id AND previous.approved
JOIN sys_api current_list ON current_list.id = previous.api_id
  AND current_list.endpoint_code = 'scheduled-task.list' AND current_list.service = 'agent-service' AND current_list.enabled
JOIN sys_api history ON history.endpoint_code = 'scheduled-task.history' AND history.service = 'agent-service'
  AND history.http_method = 'POST' AND history.http_path = '/scheduled-tasks/history' AND history.kind = 'read'
WHERE s.skill_code = 'skill_0cca0fb2fdb8e9ed4c51af6d4544984e'
ON CONFLICT DO NOTHING;

-- 同步草稿绑定列表，保留管理员编辑过的正文、名称、示例和启停状态。
UPDATE skill_definition_draft d SET endpoint_codes = ((d.endpoint_codes::jsonb) || '["scheduled-task.history"]'::jsonb)::text
WHERE d.skill_code = 'skill_0cca0fb2fdb8e9ed4c51af6d4544984e'
  AND (d.endpoint_codes::jsonb) ? 'scheduled-task.list' AND NOT ((d.endpoint_codes::jsonb) ? 'scheduled-task.history')
  AND EXISTS (SELECT 1 FROM sys_skill s JOIN skill_api sa ON sa.skill_id = s.id AND sa.approved
              JOIN sys_api a ON a.id = sa.api_id AND a.endpoint_code = 'scheduled-task.history'
              WHERE s.skill_code = d.skill_code);
