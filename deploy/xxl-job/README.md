# XXL-JOB 调度服务

本目录使用官方 3.5.0 调度中心和独立 MySQL。MySQL 仅连接调度中心，数据助手业务数据仍保存在 PostgreSQL；MySQL 不映射到宿主机端口，管理页面默认仅绑定本机 `127.0.0.1:18080`。

首次创建数据库卷之前，部署环境须提供 `XXL_JOB_MYSQL_PASSWORD`、`XXL_JOB_ADMIN_PASSWORD` 和 `XXL_JOB_EXECUTOR_TOKEN`；密码和令牌不能写入仓库。SQL 为官方 3.5.0 版本，去掉了示例任务与示例执行器；首次初始化时替换官方默认管理员密码，并创建知识库执行器组及清理任务。任务默认每 30 秒触发，可通过 `XXL_JOB_CLEANUP_CRON` 修改。初始化脚本仅对新卷执行，修改环境变量不会重置已有卷的密码、令牌或任务配置；已有卷需要在调度中心调整。

知识库执行器使用 `KNOWLEDGE_JOBS_ENABLED=true` 开启，并提供 `KNOWLEDGE_JOBS_ADMIN_ADDRESS`、`KNOWLEDGE_JOBS_ACCESS_TOKEN`。`KNOWLEDGE_JOBS_EXECUTOR_ADDRESS` 必须配置成调度中心可访问的执行器地址；多个执行器需分别配置不同的可达地址和端口。执行器令牌需与调度中心该执行器组配置的令牌相同。

初始化时注册六个分片广播任务：`knowledgeXmindParse`（解析）、`knowledgeRelationIndex`（关系索引）、`knowledgeDocumentIndex`（文档索引）、`knowledgeTaskRecoveryScan`（核实失联任务）、`knowledgeHistoricalRelationCleanup` 和 `knowledgeHistoricalDocumentCleanup`（历史索引清理）。解析和索引每次执行最多领取一份资料任务；多节点的互斥依靠业务 PostgreSQL 中的任务状态与锁，不依赖分片参数保证。清理任务失败状态保存在业务 PostgreSQL 中，过一分钟后才可再次处理。失联扫描将任务转为待核实，并检查组件状态或对象存储。已完成的结果直接登记。XMind 解析尚未登记产物路径时可以重新入队。仍无法确认结果的任务保持待核实。

知识库解析与建索引不再由 Spring 定时注解触发；未开启 XXL-JOB 执行器或调度中心不可用时，相关任务不会自动执行。旧 MySQL 数据卷不会重新运行初始化脚本，升级已有环境时须在调度中心补建上述解析、索引及失联检查任务并启用。

迁移到新服务器时，新建的 MySQL 数据卷会自动导入项目内的默认任务定义；这不会带上用户在旧调度中心调整过的执行频率、启停状态或其他配置。如需原样保留这些调整，还需迁移旧调度中心的 MySQL 数据，并安全提供调度中心密码和执行器令牌；恢复后检查执行器地址是否适用于新服务器。当前项目尚未提供包含业务数据和调度配置的一键备份恢复工具，上述迁移路径尚未完成端到端验证。

部署前须检查调度服务版本、令牌、端口连通性和 MySQL 持久卷，并验证任务在目标部署环境中的注册、执行、重试和多实例行为。任务失联后的状态核实和恢复仍需按任务台账继续完成。
