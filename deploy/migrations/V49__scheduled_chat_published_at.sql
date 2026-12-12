-- 结果进入原聊天的时刻与计划触发时间、执行结案时间分开保存。
ALTER TABLE agent_scheduled_run ADD COLUMN published_at TIMESTAMPTZ;
