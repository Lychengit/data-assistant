INSERT INTO xxl_job_info(job_group,name,author,schedule_type,schedule_conf,misfire_strategy,
    executor_route_strategy,executor_handler,executor_block_strategy,executor_timeout,executor_fail_retry_count,
    glue_type,glue_updatetime,trigger_status,trigger_last_time,trigger_next_time,add_time,update_time)
SELECT j.job_group,'清理重复文档索引','data-assistant','CRON',j.schedule_conf,'DO_NOTHING',
    'SHARDING_BROADCAST','knowledgePageIndexDuplicateCleanup','SERIAL_EXECUTION',0,0,
    'BEAN',NOW(),1,0,0,NOW(),NOW()
FROM xxl_job_info j JOIN xxl_job_group g ON g.id=j.job_group
WHERE g.app_name='data-assistant-knowledge' AND j.executor_handler='knowledgeHistoricalDocumentCleanup'
  AND NOT EXISTS (SELECT 1 FROM xxl_job_info existing
                   WHERE existing.job_group=j.job_group AND existing.executor_handler='knowledgePageIndexDuplicateCleanup')
ORDER BY j.id LIMIT 1;
