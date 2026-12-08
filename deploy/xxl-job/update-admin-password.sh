#!/bin/sh
set -eu
encoded=$(printf '%s' "$XXL_JOB_ADMIN_PASSWORD" | base64 | tr -d '\n')
token=$(printf '%s' "$XXL_JOB_EXECUTOR_TOKEN" | base64 | tr -d '\n')
cron=$(printf '%s' "$XXL_JOB_CLEANUP_CRON" | base64 | tr -d '\n')
MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -u root xxl_job \
  -e "UPDATE xxl_job_user SET password=SHA2(FROM_BASE64('$encoded'),256) WHERE username='admin';
      INSERT INTO xxl_job_group(app_name,name,address_type,access_token,update_time)
        VALUES ('data-assistant-knowledge','数据助手知识库',0,FROM_BASE64('$token'),NOW());
      SET @group_id=LAST_INSERT_ID();
      INSERT INTO xxl_job_info(job_group,name,author,schedule_type,schedule_conf,misfire_strategy,
        executor_route_strategy,executor_handler,executor_block_strategy,executor_timeout,executor_fail_retry_count,
        glue_type,glue_updatetime,trigger_status,trigger_last_time,trigger_next_time,add_time,update_time)
      VALUES (@group_id,'清理历史关系索引','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeHistoricalRelationCleanup','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()),
       (@group_id,'清理历史文档索引','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeHistoricalDocumentCleanup','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()),
       (@group_id,'解析 XMind','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeXmindParse','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()),
       (@group_id,'建立关系索引','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeRelationIndex','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()),
       (@group_id,'建立文档索引','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeDocumentIndex','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW()),
       (@group_id,'检查失联任务','data-assistant','CRON',FROM_BASE64('$cron'),'DO_NOTHING',
        'SHARDING_BROADCAST','knowledgeTaskRecoveryScan','SERIAL_EXECUTION',0,0,'BEAN',NOW(),1,0,0,NOW(),NOW())"
