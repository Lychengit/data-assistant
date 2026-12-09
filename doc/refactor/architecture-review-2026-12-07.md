# 数据助手架构审查

2026-12-07，基于当前工作区源码，包括尚未提交的知识库改造。审查对象为用户发问到工具执行、资料导入到检索回答，以及服务间的状态和故障边界。

## 总体判断

**建议保留现有服务划分和 Agent 调用方式。** 接口定义由业务代码提供，Agent 负责选择，网关负责执行授权，知识库服务负责资料可见性，Python 服务负责索引和检索。这些职责适合项目目标。问题集中在三个交接处：会话已经占用但工具目录尚未返回，数据库已登记意图但组件执行结果尚未确定，以及组件已经给出判断但原文证据尚未通过整条链路。

**优先修会话失败收尾、知识库任务恢复和原文件一致性。** 这三项在现有规模就影响正确性。检索结果语义应在扩大资料量前处理，跨库并发和可替换能力应在增加节点或第三种检索方式前处理。下文的验收条件是建议，已经做过的验证单列于文末。

## 一、Agent 怎样选择技能和接口，谁决定能否执行

1. **发现。** 每轮用当前用户登录身份向网关取接口目录和技能摘要。业务服务启动时扫描 Spring 路由、接口注解和 DTO，生成按 `endpointCode` 查询的 JVM 元数据。数据库保存接口注册、启停与授权关系，网关按服务缓存元数据 30 秒，查询时重新计算用户可见范围。新建接口不等于给用户授予接口。[注解扫描](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java) · [元数据缓存](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java) · [授权目录](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java)
2. **选择。** 模型同时看见有权使用的技能和接口摘要，需要流程说明可选 `skill_details`，需要参数契约可选 `interface_details`，调用业务接口统一使用 `call_interface`。提示词引导先查详情；是否已经查过详情本身不是授权条件。带附件的技能另有受控脚本工具，执行前重新读取当前授权附件，只允许运行包内的 Python 文件，使用独立、无网的临时容器。[工具目录及执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java) · [脚本执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java)
3. **授权。** 不带技能编码时，可直接调用的接口来自角色直配接口与角色技能已批准接口的并集。带技能编码时，同时检查用户可触发该技能且接口在该技能的批准清单内。个人技能归本人可见；若某接口只经个人技能获得，调用时需带相应技能编码。接口服务还须按可信登录身份处理自己的数据范围。[权限公式](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java) · [网关执行](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java)
4. **写确认。** 运行时按所选编码查询程序提供的读写标签，写操作交给 AgentScope 挂起确认，未知编码被拒绝。恢复执行时，网关重新检查身份、接口状态、读写类型和当前授权，并按用户、会话及接口编码消费一次性确认凭据，再签名转发。保留这条链和现有确认语义。确认已被领取后节点宕机，按已定策略重新发起任务和确认。[动态确认](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java) · [恢复入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java) · [确认消费](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java)

### 发现 1 · 高优先级：一个服务的目录故障可能拖住整个会话

`ChatService.launch` 先取得会话租约、写入轮次开始标记，再调用 `toolPlane.catalogFor`。负责失败收尾的 `try` 从更后面的运行时启动处开始。若目录请求在这里抛错，这条路径会绕过释放租约和清理标记的逻辑。下一次提问还会先检查租约，因此服务恢复后，同一会话仍可能显示“上一轮还在处理”。这是从代码能追到的异常路径，本轮未注入故障重放。[会话启动与收尾](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java) · [Redis 轮次租约](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/RedisSessionTurnGate.java)

影响又被目录聚合放大。某个已授权业务服务的元数据缓存过期且刷新失败时，目录接口返回整体 503。即使用户想问健康的知识库，也可能无法开始。建议先让租约取得后的全部初始化共用一次收尾，再区分“用户身份或授权库无法核实”和“某个业务服务元数据不可用”。前者拒绝，后者只公布仍能核实的能力，并标明局部故障。验收看两件事：一次目录失败后同会话能立即重试，一个服务停机时另一个已授权服务能正常使用。[目录聚合](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java)

### 发现 2 · 中优先级：模型得到的选项与真正可直调的选项不完全一致

> 此条记录审查时的个人技能路径。当前授权规则和处理结果见 [T1-37](TASKS.md#t1-37-技能授权统一走角色)。

目录会把个人技能绑定的接口合并到总接口列表，调用工具把所有接口编码都列为可选项，`skillCode` 是可选参数。一个仅通过个人技能获得的接口，模型按目录直接选择后会被网关正确拒绝。现有工具说明列出技能与接口绑定，但没有直接标出“此用户只能通过该技能调用”。建议让目录用同一次授权计算给出直调资格或可用技能上下文，保留其他接口直调。这个改动解决模型误选，也可去掉目录组装过程中对角色、技能和已批准接口的重复查询。[目录构建](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java) · [调用判定](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java)

接口摘要原有适用和不适用场景，Agent 构造接口候选时主要保留编码、名称、简介和读写属性。编码和简介又出现在工具描述、枚举及轮次提示中。建议先去掉重复表达，保留能区分相似接口的短场景，完整契约继续按编码读取。共用系统提示保留授权、证据和外部文本规则，具体业务示例尽量归相应技能。验收用两个用途相近的接口，分别观察首选命中和每轮目录 token。[Agent 工具目录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java) · [系统提示](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java)

## 二、知识库从文件到回答的职责

- **资料进入。** 管理端支持上传、配置知识库服务所在主机能访问的目录、选择文件、版本替换和重新处理。原文使用项目对象存储抽象。知识库角色与检索能力分别配置；目前 XMind 解析后进入 LightRAG，PDF 进入 PageIndex。一个库勾选两种能力，仍由各自支持的格式决定具体文件会建立哪种索引。[资料管理](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDocumentService.java) · [目录来源](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDirectory.java) · [关系索引](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/RelationIndexing.java)
- **后台处理。** XXL-JOB 触发解析、两类索引、失联检查和两类历史清理。解析及索引通过 PostgreSQL 任务表领取，短事务提交执行标识，耗时工作在事务外执行，登记结果时复核执行标识。心跳失联进入待核实，旧执行者无法直接提交成功；同资料冲突操作受限。分片广播负责触发，资料互斥依赖业务库。这个分工值得保留。[任务表约束](../../deploy/migrations/V37__knowledge_document_tasks.sql) · [任务实现](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeTasks.java) · [调度配置](../../deploy/xxl-job/README.md)
- **检索与授权。** Agent 通过知识库技能或已授权接口发现当前用户可访问的库，按库编码、能力及原话查询，一次请求选一种能力。知识库 Java 服务在检索前、返回前均复核当前库权限。LightRAG 使用按库派生的 workspace 和 PostgreSQL 图、向量、状态存储；PageIndex 使用按库隔离的 SDK 目录，自行选文档，无需模型枚举全库文档 ID。两个 Python 服务作为独立内部适配服务由 Java 调用。[知识库入口](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java) · [LightRAG](../../lightrag-service/app.py) · [PageIndex](../../pageindex-service/app.py)
- **来源。** PageIndex 返回判断文字，适配器另取引用页原文；LightRAG 返回原文、实体、关系及相关资料标识。Java 校验来源所属库、当前版本和索引状态，多来源关系有一项无法核实就不展示该关系。Agent 能收到原文与模型归纳，前端显示文件入口，打开原文再次核对权限。保留稳定的文件 URL；历史版本可授权追溯，常规检索只展示当前版本。[来源核验](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml) · [原文件访问](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeSourceController.java) · [页面展示](../../web/src/components/TurnBlock.vue)

### 发现 3 · 高优先级：未发送、执行中和未知结果需要不同出口

一个可定位的例子是模型配置停用。只要 Python 健康检查通过，调度就可领取资料；Java 客户端在发送 HTTP 之前读取模型配置，找不到模型便抛异常。PageIndex 和 LightRAG 索引的外层处理都可能将这类异常记成“结果待核实”。此时组件甚至没收到请求，资料却会因待核实而挡住删除或替换。LightRAG 的只读状态接口也复用了需要读取模型密钥的同一调用方法，恢复配置和核实索引因此互相牵连。[调用前检查](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/InternalModelClient.java) · [PDF 任务](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/PageIndexing.java) · [关系任务](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/RelationIndexing.java) · [状态查询](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/LightRagClient.java)

建议在现有任务表上明确三条退出路径。能证明没有发出的请求登记明确失败，修好配置后可重试；已经发出但结果未知的保留待核实，并继续禁止冲突操作；查到组件完成后再原子登记成功。只读状态核实仅应依赖身份、资料标识和相应存储。对于确实无法自动判断的中断，管理端应展示待核实原因及可用的核实方式，避免操作员在“等”与“重试”之间猜测。[当前核实任务](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeTaskRecoveryJob.java)

当前自动核实只覆盖 LightRAG 已经 `processed` 的资料。Java 节点中断、LightRAG 继续完成、另一节点登记结果，已有隔离实验。LightRAG 自身中断后，SDK 按工作区恢复队列曾在实验中成功，尚未接入正式路径；启动前须能协调同库其他工作。PageIndex 的完整索引复用、未完成目录的安全处置，以及 XMind 解析产物的待核实恢复也尚未闭环。调用超时仍应保留冲突限制。验收分别覆盖请求未发出、Java 中断但组件仍运行、组件自身中断，明确每种情况下谁有资格结束任务。[任务台账及隔离实验](TASKS.md)

### 发现 4 · 高优先级：同一份资料的生命周期跨了两个写服务

管理服务负责上传、写版本和标记删除，知识库服务负责索引、切换版本及真正清理。上传方法的事务含对象存储传输，替换还会在锁住当前版本后再上传。大文件或慢对象存储因而可以长时间占用业务连接和资料锁。[版本行锁](../../management-service/src/main/resources/mapper/KnowledgeVersionMapper.xml)

**原文件回滚清理已修正。** 上传与替换共用的事务回调只在 Spring 明确报告回滚时删除本次新建的对象。提交结果未知时保留原文件，并记录资料 ID 和对象键。核实时，在确认原事务已结束后，用日志中的对象键到业务主库查询 `SELECT id, version_state FROM knowledge_document WHERE storage_key = :storageKey`，覆盖当前、待切换和历史版本。有记录就保留原文件，已确认无引用才可人工清理。数据库暂不可用或事务结果仍未查清时继续保留。[上传与补偿](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDocumentService.java)

修正后使用隔离 H2 数据库、Spring JDBC 事务和本地对象存储验证。上传 A 成功后，用 B 替换 A：明确回滚时 B 的记录和文件均不存在，A 仍可读；数据库提交成功后模拟确认回执丢失时，B 的引用存在且文件内容完整，A 仍可读。版本查询使用测试替身，此验证范围是上传回调与原文件保留，未模拟实际 PostgreSQL 网络故障。

管理端按组先写删除标记，再逐版本同步调用知识库服务。知识库删除和重建在远程清理期间持有 PostgreSQL **会话锁和连接**。中间节点退出后留有分步状态，但当前删除调用仍可能需要管理员再次触发。建议管理端保留页面和命令入口，知识库服务统一拥有资料状态变更，用现有任务表协调耗时操作。上传传输放在事务外，短事务绑定已存对象与版本；提交结果未知先核对引用，再决定清理。验收应覆盖慢上传期间同资料的可用性、提交结果未知时原文可找回，以及删除已受理后节点重启可以继续。[管理删除入口](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeDocumentController.java) · [实际删除](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDeletion.java) · [重建准备](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeReprocess.java)

**版本组还存在一处值得先验证的交错。** 旧版 A 仍是当前版本、新版 B 已进入准备时，调度仍可给 A 登记待建索引。若 B 先就绪，版本切换根据 A 当时是否已索引决定历史清理状态；A 随后才返回成功时，保存结果的 SQL 未复核版本或重新登记历史清理。这样即使 Java 隐藏了 A，组件里也可能长期保留 A 的索引。该窗口来自源码推演，本轮未复现。验收以“迟到的旧版本最终被清理”为准，保留用户已接受的新旧索引短暂共存。[切换条件](../../knowledge-service/src/main/resources/mapper/KnowledgeVersionMapper.xml) · [任务结果写入](../../knowledge-service/src/main/resources/mapper/KnowledgeTaskMapper.xml) · [历史清理选择条件](../../knowledge-service/src/main/resources/mapper/HistoricalIndexMapper.xml)

### 发现 5 · 高优先级：回答链路可能把“有判断”“有原文”和“结果太大”混在一起

- **有判断，缺证据。** PageIndex 可以只浏览目录就给出文字判断。Java 在轨迹和来源通过核验时，只要判断非空就可返回 `success`，即使原文证据为空。外层 Agent 仍可能正确回答“不知道”，但调用方无法靠这个状态区分“系统完成了检索”和“确有原文支持回答”。建议保留组件判断，同时明确原文证据是否存在；没有证据的肯定判断不能充当事实依据。[PageIndex 检索](../../pageindex-service/app.py) · [Java 结果判定](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java)
- **网关丢弃大响应的问题已在代码中修复。** 审查时，超过 256 KiB 的成功响应会被替换为提示，原文和来源一同丢失。随后按用户决定移除该限制，统一调用将业务接口返回的完整正文交给调用方，AgentScope 可以接收后再按已有机制处理。网关仍将单次下游响应读入内存。[网关转发](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java) · [下游读取](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java)

### 发现 6 · 扩容前处理：库之间已分数据，仍共用执行锁

PageIndex 的建索引、检索和删除共用一个进程锁。LightRAG 的常规读写也通过同一进程锁，独立只读状态查询除外。因此同一组件中 A 库长时间建索引，B 库的短查询可能一直排队，直到上游超时。直接增加 Python worker 又会产生多个互不协调的进程锁。PageIndex 还要按业务资料 ID 分页扫描 SDK 文档元数据做映射查询，这会影响大库的单资料管理耗时。[PageIndex 实现](../../pageindex-service/app.py) · [LightRAG 实现](../../lightrag-service/app.py)

建议先保留可控的写并发，用两个库同时建索引和提问，分别记录排队与执行时间。优先确认不同库能否安全并行；同库及多进程共享写入单独验证。尤其 PageIndex 的持久卷与单写者归属应在部署时明确。看一个库能否读到另一个库的数据，与另一个库变忙时自己能否继续服务，需要分别验收。

## 三、整个服务架构与扩展边界

- **接口契约与网关容错。** 服务名到服务地址的路由边界清楚，可沿用部署平台服务发现。当前医生服务会在执行前核对元数据版本，知识库的两个只读接口尚无同等核对，滚动发布时要明确旧契约能否被新实例接受。注解注册器内部还要求一个服务内路径唯一，同路径不同 HTTP 方法会被拒绝；若后续业务需要这种常见路由，应只调整内部路由索引，外部身份仍用 `endpointCode`。审查发现最终 HTTP 5xx 被误记为熔断成功，此处已修复。最终下游 5xx 和传输异常均计入失败，按一次网关转发的最终结果累计。熔断期间直接返回 503，未使用的写确认凭据仍可使用。另有耗时接口按 `knowledge.search` 在 Agent 和网关分别特判；出现下一种慢查询前，宜统一超时和重试策略的来源。[服务路由](../../gateway/src/main/java/com/djzy/assistant/gateway/core/ServiceRouter.java) · [医生服务契约核对](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/audit/RegisteredApiAspect.java) · [网关执行](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java)
- **知识库能力扩展。** 对 Agent 暴露稳定的“关系检索”和“文档定位”很合适，更换实现可以保留技能和接口编码。目前管理数据使用两个布尔列，Java 搜索分支、授权 SQL、索引条件和管理页均知道两种能力。`configuredCapabilities` 与 `implementedCapabilities` 当前由完全相同的标志生成，不能说明库中已有可检索资料。增加第三种能力前，建议按“能力编码、适用格式、处理与检索实现”集中登记，继续由 Java 统一执行库权限和来源核验；库列表只发布能准确定义的状态。现阶段无需通用插件平台。[知识库 API](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java) · [权限与能力条件](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml) · [管理页面](../../web/src/views/admin/KnowledgeView.vue)
- **存算分离。** Agent 的跨节点会话依赖共享状态和 Redis 轮次互斥。启用共享工作区时，大结果文件采用 AgentScope 的用户级隔离；同用户不同会话并非独立文件空间。会话记录、确认凭据另有会话归属。用户先前接受用户级大结果共享，这条边界应在运维和功能说明中表述一致。服务器目录来源则依赖知识库节点能看到管理员配置的路径，多机需要一致的只读挂载或明确来源由哪个节点读取。此前 Windows 目录联接样本中，扫描列出了外部文件元数据，实际打开被拒，应让扫描与打开遵循相同目录边界。[AgentScope 工作区](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java) · [目录扫描和打开](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDirectory.java) · [现场记录](TASKS.md)
- **部署和迁移。** 业务 PostgreSQL、对象存储原文及解析产物、PageIndex 索引卷、LightRAG 的 PostgreSQL 图和向量、XXL-JOB 的 MySQL 调度配置，各有独立的持久化职责；内部 Python 服务只应对受信服务开放。服务间签名校验身份和请求完整性，模型密钥也会随内部请求传递，跨主机部署须保护传输和密钥。新建 MySQL 卷能初始化六个默认任务，已有调度后台的修改需迁移 MySQL 数据。此前仅验证同一实例内导出和恢复到临时库；跨服务器恢复、执行器新地址和完整数据恢复尚未验收。迁移验收应从真实用户提问、原文件能打开和六个任务能执行来判断。[知识库服务调用边界](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApplication.java) · [基础设施](../../deploy/docker-compose.yml) · [调度部署说明](../../deploy/xxl-job/README.md)

## 四、未完成的主线与建议顺序

1. **先修会话收尾和错误分类。** 目录失败释放会话；未发送的索引调用可明确失败；已发出且结果未知的继续阻止冲突操作。这些修改边界小，可独立验收。
2. **收口资料生命周期。** 原文件在提交结果未知时已改为保留。接下来处理上传长事务，再把删除、重新处理、版本切换与历史清理纳入一致的协调方式。明确相同文本的新 XMind 版本如何结束：当前 LightRAG 会判重复，新版可能一直待切换，用户可以取消。保留“重复资料不继承首份索引”的决定。
3. **打通组件故障恢复。** 分别处理 PageIndex 已完成或部分写入、LightRAG 自身中断、XMind 解析产物中断。优先复用已验证的 SDK 能力。核实旧工作仍在执行时维持等待，完成时只登记一次。
4. **让回答结果保持可核对。** 在完整工具链上区分无结果、无权限、组件失败、判断缺证据和超限；复验真实长 PDF 与 XMind 混合提问、原文引用和撤权。已有实际 XMind 双文档样本，尚不足以推断复杂 PDF、多库并发、数千文档或整批联合理解的效果。先量召回质量，再决定扩大文件类型、支持 OCR 或批量建索引。
5. **在扩容和增加能力前收口部署。** 验证 A 库建索引时 B 库可查询、PageIndex 卷恢复、共享目录可见性、XXL-JOB 六项配置迁移；协调数据库版本、执行器与服务部署。批量目录导入目前由浏览器逐项发起，中断后剩余项需重新选择。按需评估持久导入任务。业务 SQL 仍有 JDBC 内联，迁入 MyBatis XML 是既有主线，宜随数据所有权调整分模块进行，保留当前行锁、条件更新和事务语义。

## 证据与验证范围

- **审查时执行。** 重跑当时已有的四组测试，权限公式 5 项、目录安全 4 项、网关调用 16 项、旧版响应截断 2 项，共 **27 项通过，零失败、零跳过**。覆盖了停用用户、权限并集、读写类型不一致、确认不可跨会话消费等已有用例。[权限测试](../../common/platform/src/test/java/com/djzy/assistant/common/permission/AuthorizationServiceTest.java) · [网关测试](../../gateway/src/test/java/com/djzy/assistant/gateway/GatewayDataControllerTest.java)
- **引用既有实验。** 台账记录了两份真实 XMind 的跨文档问答与两条来源、一页合成 PDF 的真实模型索引与问答、双库 LightRAG 样本的撤权，以及知识库节点退出后新节点登记已完成的 LightRAG 索引。有关范围以各条最新记录为准。[任务与实验](TASKS.md) · [知识库需求与组件选择](../知识库集成需求与讨论.md)
- **本轮边界。** 会话异常分支、跨版本交错、提交未知和全局锁争用属于代码审查结论，未在本轮制造故障或做压力测试。未重新部署业务库、运行多机迁移或验证线上状态。本次仅新增审查报告，业务实现、任务配置和既定暂缓事项沿用现状。
