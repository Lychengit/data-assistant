-- 仅限本次开发库切换。已停旧节点、应用 V51 后手工执行一次，不纳入常规迁移或启动。
-- 同一 psql 连接先执行 SET data_assistant.reset_development_plans='当前开发库名'。
BEGIN;
SET LOCAL lock_timeout='5s';
LOCK TABLE agent_scheduled_task,agent_scheduled_run IN ACCESS EXCLUSIVE MODE;
DO $reset$
BEGIN
    IF current_setting('data_assistant.reset_development_plans',true) IS DISTINCT FROM current_database() THEN
        RAISE EXCEPTION '请核对开发库名，旧节点和调度已停后再显式指定目标库';
    END IF;
    IF EXISTS (SELECT 1 FROM agent_scheduled_run WHERE state IN ('starting','running')) THEN
        RAISE EXCEPTION '存在在途期次，请先核对结果并收尾，未清除计划';
    END IF;
    IF to_regclass('agent_legacy_plan_reset') IS NOT NULL THEN
        RAISE EXCEPTION '本库已完成开发期清理，拒绝再次清空新计划';
    END IF;
END;
$reset$;
CREATE TABLE agent_legacy_plan_reset AS
    SELECT clock_timestamp() AS reset_at,count(*) AS plan_count FROM agent_scheduled_task;
-- 旧确认卡必须保留编号用于拒绝旧续跑。匹配的 SDK 挂起状态由 Agent 扫描时解除。
UPDATE agent_scheduled_run
   SET revoked_at=clock_timestamp(),proof_hash=NULL,expires_at=NULL,active_since=NULL,deadline_at=NULL,
       state=CASE WHEN write_started OR write_uncertain THEN 'outcome_unknown' ELSE 'cancelled' END,
       reason=CASE WHEN write_started OR write_uncertain THEN '业务写入结果待核实' ELSE '开发环境已切换新授权，旧计划已取消' END,
       finished_at=CASE WHEN NOT(write_started OR write_uncertain) THEN clock_timestamp() END
 WHERE state IN ('queued','awaiting_confirmation');
UPDATE agent_scheduled_run SET proof_hash=NULL,expires_at=NULL
 WHERE proof_hash IS NOT NULL OR expires_at IS NOT NULL;
DELETE FROM agent_scheduled_task;
SELECT * FROM agent_legacy_plan_reset;
COMMIT;
