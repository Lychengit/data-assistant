INSERT INTO xxl_job_group(app_name,name,address_type,access_token,update_time)
SELECT 'data-assistant-agent','数据助手定时任务',0,source.access_token,NOW()
FROM xxl_job_group source
WHERE source.app_name='data-assistant-knowledge'
  AND NOT EXISTS (SELECT 1 FROM xxl_job_group existing WHERE existing.app_name='data-assistant-agent')
ORDER BY source.id LIMIT 1;

INSERT INTO xxl_job_info(job_group,name,author,schedule_type,schedule_conf,misfire_strategy,
    executor_route_strategy,executor_handler,executor_block_strategy,executor_timeout,executor_fail_retry_count,
    glue_type,glue_updatetime,trigger_status,trigger_last_time,trigger_next_time,add_time,update_time)
SELECT g.id,'扫描聊天定时任务','data-assistant','CRON','0/5 * * * * ?','DO_NOTHING',
    'SHARDING_BROADCAST','agentScheduledTaskScan','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()
FROM xxl_job_group g WHERE g.app_name='data-assistant-agent'
  AND NOT EXISTS (SELECT 1 FROM xxl_job_info j WHERE j.job_group=g.id AND j.executor_handler='agentScheduledTaskScan')
ORDER BY g.id LIMIT 1;

-- 记忆整理按账号设置领取新增轮次，错过调度由下轮继续，不触发用户创建的计划。
INSERT INTO xxl_job_info(job_group,name,author,schedule_type,schedule_conf,misfire_strategy,
    executor_route_strategy,executor_handler,executor_block_strategy,executor_timeout,executor_fail_retry_count,
    glue_type,glue_updatetime,trigger_status,trigger_last_time,trigger_next_time,add_time,update_time)
SELECT g.id,'整理新增对话记忆','data-assistant','CRON','0 0/5 * * * ?','DO_NOTHING',
    'ROUND','agentMemoryConsolidate','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()
FROM xxl_job_group g WHERE g.app_name='data-assistant-agent'
  AND NOT EXISTS (SELECT 1 FROM xxl_job_info j WHERE j.job_group=g.id AND j.executor_handler='agentMemoryConsolidate')
ORDER BY g.id LIMIT 1;
