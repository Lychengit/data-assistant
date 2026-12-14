# 框架接入审查与职责划分

2026-12-13 · [系统规格 ADR-39](../数据助手-系统设计规格说明书-harness-v1.0.md#1-关键决策记录adr-摘要) · [主线台账](TASKS.md) · [用户记忆方案及实测](user-memory-research.md)

**AgentScope 负责 Agent 的运行机制，数据助手平台负责用户记忆的业务管理。** 这条分工也适用于其他集成。先看项目实际使用的版本和调用路径。框架能直接解决的问题直接使用，只需少量适配时优先复用。出现多份可修改的数据、反复转换格式、实现大量用不到的方法或扩大访问范围时，比较部分复用与平台直接实现的成本。

本次检查了会话、消息回放、权限和确认、技能、沙箱、大结果、定时任务及两个知识库组件的主要接入路径。下文分别记录本次代码调整、未来记忆设计和需要保留的现有实现。最初审查以 AgentScope Java 2.0.3 为基线，主项目随后升级至 2.1.0-beta2。

## 已调整的代码

### 跨节点聊天续看和停止

用户在 A 节点提问，刷新页面后可能连到 B 节点。B 按上次收到的游标继续取事件。原来平台为实现 AgentScope 的完整 `MessageBus` 还维护了一套无人调用的收件箱队列，每条回复写进日志后又向无人订阅的频道广播。

现在 [SessionEventBus](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/bus/SessionEventBus.java) 只提供追加、按游标读取、发送停止信号和订阅停止信号。跨节点使用 [Redis 实现](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/bus/RedisMessageBus.java)，单实例可用内存实现。每条回复只写临时日志。Redis 日志按会话保留最近 1,000 条，默认两小时过期。断线追读和存档补发仍由 [CrossInstanceTurnRelay](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/CrossInstanceTurnRelay.java) 协调。

停止需要及时送达，继续单独推送。先记录带有效期的停止信号，再通知执行节点。订阅中断时，执行节点还能在后续流事件检查停止信号。临时日志只负责续看，不能用来恢复完整历史。

### 沙箱文件上传

当前业务接口共用 `call_interface`，业务参数在 `args` 内。旧适配器还会查找工具最外层的 `sandbox_path` 并改写工具参数说明，同名业务字段也可能触发读文件。

- [GatewayToolPlane](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java) 负责展示医生导出接口的模型入参。仅当当前目录含有 `doctor.export.upload` 且它为写操作时，才赋予从沙箱读取上传内容的能力。登记文件时使用可信的本轮会话号。
- [PlatformToolAdapter](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java) 直接使用工具的参数定义，只对目录明确允许的上传操作处理嵌套参数。同名普通字段原样保留，授权和写确认继续走原有链路。
- [SandboxArtifactMount](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SandboxArtifactMount.java) 只允许读取当前用户挂载的 `out/` 中的普通文件。路径无效、文件不可读或本轮没有挂载时，按路径上传明确失败。删除了再向框架通用工作区查找文件的分支。未指定路径的直接内容上传仍保留。
- 这个挂载只服务整轮沙箱，文件留在当前节点。独立的 [技能脚本执行器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java) 每次调用创建临时容器，不能假定容器释放后还能从整轮工作区拿到它的文件。跨节点文件续办见[沙箱快照设计](user-memory-research.md#45-连续文件处理按需保存沙箱快照)。

### PageIndex 已完成索引找回

[本地适配器](../../pageindex-service/app.py) 原先为找回某份资料的索引，按每页 200 条调用 `list_documents`。本地 SDK 0.8.3 每页都会重新列举和排序全库元数据。现在与[结构化索引写入](../../pageindex-service/structured_index.py)共用 SDK 的本地存储模块，单次找回调用一次 `DocStore.list_metas()`，按资料、任务、完成状态、索引编号和优先保留项筛选。

保留外部清理接口的分页和库隔离。这次只减少重复扫描，单次查找仍需读取全库元数据。升级 PageIndex 时须复核本地存储 API、字段和状态语义。

## 用户记忆的设计调整

以下为 [T1-55](TASKS.md#t1-55-升级-agentscope-21-接入原生会话日志和原生压缩) 和 [T1-57](TASKS.md#t1-57-用户记忆与个人技能) 的实施依据。实际接入与验证记录见这两项主线任务。

| 用户场景 | 复用的能力 | 平台职责与原因 |
| --- | --- | --- |
| 继续聊天和压缩上下文 | AgentScope 2.1 原生会话日志、压缩和确认恢复 | 用共享 PostgreSQL，日志使用单独的原生 JDBC 命名空间。聊天完整历史从日志生成，避免压缩后丢失早期气泡。 |
| “我当时怎么说的” | 原生会话日志 API 读取原始消息 | 按稳定用户身份和来源筛出可见原文。原生搜索实测能匹配内部提示和工具数据，建议先检索可重建的可见消息索引，再通过日志核对。 |
| “以后周报先写结论”或“忘掉这个习惯” | 本轮模型理解意图并调用工具 | 在 PostgreSQL 按条更新、撤回、查来源，用 MyBatis XML 直接搜索。原生记忆会同时写主文件和日记，旧合并任务也能写回已纠正的说法。平台不再生成一套 Markdown 副本。 |
| “把刚才的流程存成我的技能” | 复用模型提炼和按需工具调用 | 个人步骤本人保存即可使用。无需管理员发布、角色授予或转换成技能文件包。执行每一步仍按当前业务权限校验。 |
| 自动整理和定时执行 | 复用现有 XXL-JOB 基础设施 | 记忆整理按新增消息处理，空闲达阈值后才调用模型。用户计划只记录话术，执行时可以选用本人技能。两个功能独立开关，共用的验签和执行器配置不依赖聊天计划管理权限。 |

升级验收时重点检查两处。先核实 [SharedResultReader](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java) 处理的长单行、中文、表情续读在 2.1 原生分段能力下是否完整，能满足再移除重复分段逻辑。再核实大结果在工具元数据、日志和[审计记录](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcAgentEventFactWriter.java)中的副本，保留授权回读和审计所需数据。当前尚未得出可以直接删除审计正文的结论。

## 核查后保留的边界

| 路径 | 保留理由 |
| --- | --- |
| 框架确认和网关授权 | 模型调用前的二次确认、执行时的身份授权和业务数据范围各有作用。免二次确认仍须复核权限。 |
| PostgreSQL 会话状态、Redis 轮次互斥及平台确认领取 | 共享状态负责跨节点恢复，轮次互斥阻止同时执行，确认领取防止多个节点同时恢复同一笔操作。 |
| 原生大结果转存和受限分段读取 | 正文由共享工作区保存。平台仅允许按可信用户读取获准的结果路径，不向模型开放通用文件系统。 |
| 平台技能、脚本附件和对象存储 | 按当前版本和授权取回所需内容，脚本在临时容器中执行。把技能复制到框架默认技能目录会多出一份需要同步授权和更新的内容。 |
| 知识库索引与来源核对 | 保留原始 PDF 和直接构建的结构树，避免额外转为 PDF。来源位置只展示能够核对的信息。[LightRAG](../../lightrag-service/app.py) 复用 SDK 处理中断任务，平台负责资料归属、任务协调和清理。 |

LightRAG 核对重复记录时仍会遍历工作区，部分关系来源也需分别读取。这两项属于查询性能问题。若后续按 `track_id` 查重复记录，须先验证所有相关记录可定位，避免漏清理。批量读取来源也需要验证原文引用和归属不变。本次保留现有规则。

## 验证范围

- 最后一轮 Java 复验通过 114 项（运行时 80 项，Web 34 项），涵盖工具契约、写确认、挂载工件读取、Redis 跨节点追读和停止推送、断线补发与沙箱容器。大结果另用临时 PostgreSQL 16、Docker 和独立 JVM 验证用户隔离、跨会话续读及 Unicode 分段，4 项均通过。未启用依赖完整在线服务的撤权与附件联调。
- PageIndex 使用真实本地 SDK 的 4 个测试索引和 0 至 20,001 条模拟元数据核对结果。20,001 条模拟记录的一次找回，清单读取次数由 101 次降至 1 次。该数字只统计调用次数，未测同规模真实磁盘延迟。
- 记忆结论来自[隔离实验](user-memory-research.md#24-长期记忆存储实测和取舍)。完整产品流程以任务台账中的实施和验收为准。
