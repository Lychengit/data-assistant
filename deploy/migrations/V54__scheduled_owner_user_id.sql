-- 停旧节点后整套切换。旧 owner_user_id 实际是登录名，只有原会话也属于同一账号时才接管。
ALTER TABLE agent_scheduled_task ADD COLUMN verified_owner bigint;
ALTER TABLE agent_scheduled_run ADD COLUMN verified_owner bigint;
ALTER TABLE agent_scheduled_operation_receipt ADD COLUMN verified_owner bigint;

UPDATE agent_scheduled_task t SET verified_owner=u.id
FROM agent_session_owner s JOIN sys_user u ON u.id=s.user_id
WHERE s.session_id=t.session_id AND u.username=t.owner_user_id;

UPDATE agent_scheduled_run r SET verified_owner=u.id
FROM agent_session_owner s JOIN sys_user u ON u.id=s.user_id
WHERE s.session_id=r.session_id AND u.username=r.owner_user_id
  AND u.created_at<=r.scheduled_at AND u.created_at<=r.ready_at;

-- 结案回执指向执行编号，其他回执指向计划编号。已删除的计划可由保留的期次证明归属。
WITH targets AS (
    SELECT id,verified_owner,false AS is_run FROM agent_scheduled_task
    UNION ALL SELECT task_id,verified_owner,false FROM agent_scheduled_run
    UNION ALL SELECT id,verified_owner,true FROM agent_scheduled_run
)
UPDATE agent_scheduled_operation_receipt c SET verified_owner=u.id
FROM targets t JOIN sys_user u ON u.id=t.verified_owner
WHERE t.id=c.target_id AND t.is_run=(c.endpoint_code='scheduled-task.resolve')
  AND u.username=c.owner_user_id AND u.created_at<=c.committed_at;

-- 找不到原会话或目标时只隔离保留原记录。运行时不会读取隔离表，不能将旧数据分给同名新账号。
DO $quarantine$
BEGIN
    IF EXISTS (SELECT 1 FROM agent_scheduled_task WHERE verified_owner IS NULL)
       OR EXISTS (SELECT 1 FROM agent_scheduled_run WHERE verified_owner IS NULL)
       OR EXISTS (SELECT 1 FROM agent_scheduled_operation_receipt WHERE verified_owner IS NULL) THEN
        CREATE TABLE agent_scheduled_unmatched_v54 AS
        WITH plans AS (DELETE FROM agent_scheduled_task WHERE verified_owner IS NULL RETURNING *),
             runs AS (DELETE FROM agent_scheduled_run WHERE verified_owner IS NULL RETURNING *),
             receipts AS (DELETE FROM agent_scheduled_operation_receipt WHERE verified_owner IS NULL RETURNING *)
        SELECT 'task' AS source_table,to_jsonb(p)-'verified_owner' AS original_row FROM plans p
        UNION ALL SELECT 'run',to_jsonb(r)-'verified_owner'-'proof_hash' FROM runs r
        UNION ALL SELECT 'receipt',to_jsonb(c)-'verified_owner' FROM receipts c;
        RAISE WARNING '归属无法核实的定时任务数据已隔离至 agent_scheduled_unmatched_v54';
    END IF;
END;
$quarantine$;

-- 原列转型保留 NOT NULL、索引和回执联合主键。仅注销账号级联删除，删除计划仍保留期次和回执。
ALTER TABLE agent_scheduled_task
    ALTER COLUMN owner_user_id TYPE bigint USING verified_owner,
    ADD FOREIGN KEY (owner_user_id) REFERENCES sys_user(id) ON DELETE CASCADE;
ALTER TABLE agent_scheduled_run
    ALTER COLUMN owner_user_id TYPE bigint USING verified_owner,
    ADD FOREIGN KEY (owner_user_id) REFERENCES sys_user(id) ON DELETE CASCADE;
ALTER TABLE agent_scheduled_operation_receipt
    ALTER COLUMN owner_user_id TYPE bigint USING verified_owner,
    ADD FOREIGN KEY (owner_user_id) REFERENCES sys_user(id) ON DELETE CASCADE;
ALTER TABLE agent_scheduled_task DROP COLUMN verified_owner;
ALTER TABLE agent_scheduled_run DROP COLUMN verified_owner;
ALTER TABLE agent_scheduled_operation_receipt DROP COLUMN verified_owner;

-- V51 的角色、功能及账号状态触发器共用此函数。仍按账号顺序锁定并复核剩余角色授权。
CREATE OR REPLACE FUNCTION pause_unauthorized_plans(account_ids bigint[]) RETURNS void LANGUAGE plpgsql AS $$
DECLARE
    affected bigint[];
    explanation CONSTANT text := '创建者的定时任务权限已撤销';
BEGIN
    PERFORM id FROM sys_user WHERE id=ANY(account_ids) ORDER BY id FOR UPDATE;
    SELECT array_agg(u.id) INTO affected FROM sys_user u
      WHERE u.id=ANY(account_ids)
        AND NOT EXISTS (SELECT 1 FROM active_user_feature f WHERE f.user_id=u.id AND f.feature_code='SCHEDULED_TASK');
    IF affected IS NULL THEN RETURN; END IF;
    UPDATE agent_scheduled_task t SET paused=true,pause_reason=explanation,config_revision=config_revision+1,
        next_run_at=COALESCE(next_run_at,(SELECT max(r.scheduled_at) FROM agent_scheduled_run r
                                         WHERE r.task_id=t.id AND r.owner_user_id=t.owner_user_id))
      WHERE t.owner_user_id=ANY(affected) AND t.pause_reason IS DISTINCT FROM explanation;
    UPDATE agent_scheduled_run SET revoked_at=clock_timestamp(),proof_hash=NULL,reason=explanation,
        expires_at=CASE WHEN state IN ('starting','running') THEN clock_timestamp() END,
        finished_at=CASE WHEN state IN ('queued','awaiting_confirmation') THEN clock_timestamp() END,
        state=CASE WHEN state IN ('queued','awaiting_confirmation') THEN 'cancelled' ELSE state END
      WHERE owner_user_id=ANY(affected) AND revoked_at IS NULL
        AND state IN ('queued','awaiting_confirmation','starting','running');
END;
$$;
