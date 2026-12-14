# XXL-JOB 调度服务

## 个人记忆的后台整理

`agent-scheduled-task-job.sql` 同时登记计划扫描和 `agentMemoryConsolidate`。已有卷在调度库执行一次下方命令，核对两个处理器已启用。重复执行不会覆盖已有时间配置。调度中心不保存用户偏好或模型密钥。

| 设置 | 默认值与用法 |
| --- | --- |
| `AGENT_MEMORY_LEARNING_ENABLED` | 默认跟随 `AGENT_SCHEDULED_TASKS_ENABLED`。可单独设为 true，沿用同一 Agent 执行器地址和令牌。仅启用记忆时可停掉调度中心的计划扫描，反之亦然。 |
| 调度中心 `agentMemoryConsolidate` | 默认 `0 0/5 * * * ?`，每 5 分钟检查一次。有多个节点时轮询选择一个，领取使用 PostgreSQL 短事务与租约。 |
| `AGENT_MEMORY_IDLE_SECONDS` | 默认 600 秒。仅本人开启自动学习后新完成的普通对话参加。无增量不调模型。 |
| `AGENT_MEMORY_DAILY_REQUESTS`、`AGENT_MEMORY_DAILY_TOKENS` | 按上海自然日，每位用户默认每天最多预留 12 次、30,000 Token。同一账号所有会话和节点共享，其他用户单独计量。每段及最终合并分别预占，任一额度不足时推迟，按供应商返回的总用量校正到原预占日。失败无回执时不退还预占。 |

当日调用次数用完后，该账号未完成的学习任务最早在上海时间次日零点参加下一轮扫描。若用户在 23:58 发完消息，按默认空闲 10 分钟计算，最早 00:08 才符合条件。仅本批 Token 不足时，仍在 15 分钟后重查。无需新增零点任务。

记忆管理接口需要配置 `AGENT_INBOUND_GATEWAY_SECRET`。是否提供跨聊天记忆、个人技能和聊天定时任务分别由角色功能权限决定。普通聊天、显式记住和创建个人技能均不等待后台整理。查看 `agent_memory_process` 的下次处理时间、重试次数和错误类别可排查积压，`partial_offset` 表示超长原话的已读位置。临时摘记属于私人内容，不写日志。查看 `agent_memory_usage` 可核对调用量。

升级时暂停调度和旧服务，按顺序应用至 V55，在同一维护窗口切换 Agent 和网关。V54 用原会话与账号核实计划、执行记录和回执属主，切换为 `sys_user.id`。若出现 `agent_scheduled_unmatched_v54`，应核对隔离记录，禁止直接凭登录名认领。V55 为跨批次、跨日整理增加临时进度。历史计划清理脚本只供已确认的本机开发库使用，禁止加入通用启动。

## 聊天定时任务

管理员只需在「角色授权 → 功能权限」勾选「定时任务」。平台自动提供「聊天定时任务」内置技能，普通技能授权和接口直配不能授予计划管理权限。用户失去最后一个授权角色时，已有计划暂停，排队和待确认期次取消，后台凭据失效。恢复权限后由本人主动恢复，周期计划从当前时间计算，已过期的一次性计划需指定新的未来时间。已发出的业务写操作仍按实际结果收尾，未知结果留待核实。

新环境初始化时会登记 `data-assistant-agent` 执行器组和 `agentScheduledTaskScan`，默认每 5 秒扫描一次。已有 MySQL 卷可重复执行以下登记命令，沿用知识库执行器组已配置的令牌。

```powershell
Get-Content -Raw agent-scheduled-task-job.sql | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -u root xxl_job'
```

先在 Agent 与网关共用的业务 PostgreSQL 按序应用全部迁移，再给 Agent 配置 `AGENT_SCHEDULED_TASKS_ENABLED=true`、`XXL_JOB_ADMIN_ADDRESS` 和 `XXL_JOB_EXECUTOR_TOKEN`。本目录的调度中心地址默认是 `http://127.0.0.1:18080`。调度中心须能访问 Agent 注册的地址。Windows 本机联调可配置 `AGENT_XXL_JOB_EXECUTOR_ADDRESS=http://host.docker.internal:9998/`，其他环境按需配置执行器地址或 `AGENT_XXL_JOB_EXECUTOR_IP` 与 `AGENT_XXL_JOB_EXECUTOR_PORT`（默认 9998）。每次执行预算默认 15 分钟，可通过 `AGENT_SCHEDULED_RUN_BUDGET` 调整。多节点共用 PostgreSQL、Redis 和对象存储。Agent 调网关的后台凭据通过 HTTPS 传递，本机环回联调可用 HTTP。网关允许定时执行的服务签名密钥标识默认是 `agent-service`，更名时同步配置 `gateway.scheduled-caller-key`。

承接内置管理技能的 Agent 节点设置 `AGENT_INBOUND_GATEWAY_SECRET`，值与网关的 `GATEWAY_OUTBOUND_SECRET` 一致。网关通过服务名 `agent-service` 访问内置技能的接口目录和管理接口。网关默认按 `http://{service}:8080` 路由，在平台上可将服务的 8080 端口映射到 Agent 的监听端口，或配置 `gateway.service-base-urls[agent-service]` 指向该服务的内网地址。本机启动脚本会配置环回地址和入站密钥。

V51 首次为管理员角色开通三项功能权限，移除历史定时技能授权。聊天计划和后台记忆整理分别由 `AGENT_SCHEDULED_TASKS_ENABLED` 和 `AGENT_MEMORY_LEARNING_ENABLED` 控制，后者省略时沿用前者。两项任务共用同一个 XXL-JOB 执行器。用户的定时任务授权不影响平台后台记忆整理。

**开发环境的一次性切换。** [T1-58](../../doc/refactor/TASKS.md#t1-58-统一功能权限与聊天定时任务授权) 的[旧计划清理](../local-windows/clear-legacy-development-plans.sql)仅适用于本次开发库。停用调度扫描和旧计划入口、核实在途执行并应用 V51 后方可执行。新 Agent 接管后由扫描任务解除旧计划挂起的确认。常规部署、重启和迁移均保留用户计划和调度入口。

迁移时，用户计划、执行记录和关联会话随 PostgreSQL 迁移，报告文件随对象存储迁移。调度中心只保存入口的执行器组及轮询配置，可用上述 SQL 在目标环境登记。

本目录使用官方 3.5.0 调度中心和独立 MySQL。MySQL 仅连接调度中心，数据助手业务数据仍保存在 PostgreSQL；MySQL 不映射到宿主机端口，管理页面默认仅绑定本机 `127.0.0.1:18080`。

首次创建数据库卷之前，部署环境须提供 `XXL_JOB_MYSQL_PASSWORD`、`XXL_JOB_ADMIN_PASSWORD` 和 `XXL_JOB_EXECUTOR_TOKEN`；密码和令牌不能写入仓库。SQL 为官方 3.5.0 版本，去掉了示例任务与示例执行器；首次初始化时替换官方默认管理员密码，并创建知识库执行器组及清理任务。任务默认每 30 秒触发，可通过 `XXL_JOB_CLEANUP_CRON` 修改。初始化脚本仅对新卷执行，修改环境变量不会重置已有卷的密码、令牌或任务配置；已有卷需要在调度中心调整。

知识库执行器使用 `KNOWLEDGE_JOBS_ENABLED=true` 开启，并提供 `KNOWLEDGE_JOBS_ADMIN_ADDRESS`、`KNOWLEDGE_JOBS_ACCESS_TOKEN`。`KNOWLEDGE_JOBS_EXECUTOR_ADDRESS` 必须配置成调度中心可访问的执行器地址；多个执行器需分别配置不同的可达地址和端口。执行器令牌需与调度中心该执行器组配置的令牌相同。

初始化时注册八个分片广播任务，包括解析、关系索引、文档索引、失联核实、历史关系索引清理、历史文档索引清理、重复文档索引清理和资料删除及重建。解析、索引及资料维护每次最多领取一份资料任务。多节点同资料互斥依靠业务 PostgreSQL 中的任务状态与锁。失联扫描核实组件状态或对象存储，找到已完成结果时直接登记。PageIndex 查询成功且没有完整结果时可补跑一次。XMind 解析尚未登记产物路径时可以重新入队。

已有 MySQL 数据卷可在 `deploy/xxl-job` 目录用下列命令登记重复索引清理任务。命令读取容器的数据库凭据并沿用历史文档清理任务的触发周期，可以重复执行。

```powershell
Get-Content -Raw pageindex-cleanup-job.sql | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -u root xxl_job'
```

已有 MySQL 数据卷使用同一方式登记 `knowledgeDocumentMaintenance`。命令沿用失联核实任务的周期，可以重复执行：

```powershell
Get-Content -Raw document-maintenance-job.sql | docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -u root xxl_job'
```

管理端受理删除或重建后，由 `knowledgeDocumentMaintenance` 从业务任务表领取。部署时同步更新管理服务和知识库服务，并确认旧版同步清理已结束。后台清理只在已确认的步骤之间自动恢复；若组件动作已经登记但结果未核实，资料继续保持占用，相关删除、重建或替换须等待核实。

知识库解析与建索引不再由 Spring 定时注解触发；未开启 XXL-JOB 执行器或调度中心不可用时，相关任务不会自动执行。旧 MySQL 数据卷不会重新运行初始化脚本，升级已有环境时须在调度中心补建上述解析、索引及失联检查任务并启用。

V48 起，现有的 `knowledgeTaskRecoveryScan` 也清理明确拒绝且没有资料引用的上传对象，清理失败会随扫描重试。仍待确认的上传尝试需要核对业务记录和对象状态，扫描不会按文件年龄删除。此项沿用已有的执行器组和任务配置。

LightRAG 中断后的主动恢复复用已有的 `knowledgeRelationIndex`，无需额外登记调度任务。失联检查继续按资料核对已完成结果。主动恢复与建索引、删除共用 LightRAG 进程内的知识库写锁，适用于同一个 workspace 由单个 LightRAG 进程写入的部署。多台知识库 Java 执行器连接同一个 LightRAG 时仍由该进程协调写入；多个独立 LightRAG 进程对同一个 workspace 写入需要另行处理写入归属和交接。

## 迁移调度配置

新建 MySQL 数据卷会导入项目定义的默认调度。需要保留旧调度中心的执行频率、启停状态、参数和执行器组配置时，迁移 XXL-JOB 的配置表。业务 PostgreSQL 和对象存储按各自的迁移流程处理。

1. 在源环境的 `deploy/xxl-job` 目录停止调度中心，等已触发的任务结束。将下例中的 `$backup` 设为仓库外受保护的文件路径。备份包含管理员密码哈希和执行器令牌。

   ```powershell
   docker compose stop admin
   docker compose exec -T mysql sh -c 'umask 077; MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysqldump --protocol=socket --single-transaction --no-tablespaces --set-gtid-purged=OFF --default-character-set=utf8mb4 -u root xxl_job xxl_job_group xxl_job_info xxl_job_logglue xxl_job_user > /tmp/xxl-job-config.sql'
   $mysql = docker compose ps -q mysql
   docker cp "${mysql}:/tmp/xxl-job-config.sql" $backup
   docker compose exec -T mysql rm -f /tmp/xxl-job-config.sql
   ```

2. 在目标环境准备一个新的 MySQL 卷，启动 MySQL 并等到初始化完成。MySQL 的 TCP 健康检查在正式服务启动后通过。保持目标调度中心停止，再导入并替换目标的四张配置表。自动注册组清空源环境的缓存地址，由新执行器重新注册。若使用手填地址，在启动调度前将其更新为目标执行器地址。

   ```powershell
   docker compose up -d --wait mysql
   $mysql = docker compose ps -q mysql
   docker cp $backup "${mysql}:/tmp/xxl-job-config.sql"
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket --default-character-set=utf8mb4 -u root xxl_job < /tmp/xxl-job-config.sql'
   docker compose exec -T mysql sh -c 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket -u root xxl_job -e "UPDATE xxl_job_group SET address_list=NULL WHERE address_type=0"'
   docker compose exec -T mysql rm -f /tmp/xxl-job-config.sql
   docker compose up -d admin
   ```

3. 使用源调度中心的管理员账号登录目标调度中心。目标知识库服务的执行器令牌应与恢复后的执行器组一致，并配置目标调度地址与可达的执行器地址。检查任务的 Cron、启停和参数，再核对已启用任务的执行和回调。等待目标环境运行稳定后完成切换，期间只启用一套调度中心。

部署前须检查调度服务版本、令牌、端口连通性和 MySQL 持久卷，并验证任务在目标部署环境中的注册、执行、重试和多实例行为。任务失联后的状态核实和恢复仍需按任务台账继续完成。
