# 全项目业务状态与操作语义审查

2026-12-12 · T1-51 · 审查基线 `e74fc27` · 已按本机隔离迁移演练结项。[逐项实施记录](2026-12-12-implementation.md)

上次 T1-50 核对了全部 10 个面向 Agent 的业务接口和模型可见信息。本次补查用户点按钮、服务更新状态、管理员看结果时，三方对同一件事的理解是否一致。两份清单合起来使用。[接口与工具的 11 类问题](agent-interface-contract-audit.md)

## 范围和证据

| 功能面 | 本次沿实际入口追踪的范围 |
|---|---|
| 聊天与运行时 | Vue 聊天、SSE、Java 会话与历史、共享状态、AgentScope 确认、结果投影和运行时选择。覆盖 agent-service 的 web、core、state、runtime 及 common 的 agent-spi。 |
| 定时执行 | 定时计划编辑、生成期次、领取、确认、结果回原聊天及历史回跳，业务 PostgreSQL 和 XXL-JOB 各保存什么。 |
| 知识库 | 浏览器上传和目录导入、管理及知识库服务、资料任务表、对象存储、两个 Python 组件、索引恢复、版本切换、资料及整库生命周期。 |
| 权限、业务及管理 | 登录换号、角色授权、技能发布、接口启停、模型供应商、口径字典、配置审计、链路查询及运行概览。医生接口与字典的字段级证据见 T1-50。 |
| 部署与公共实现 | 网关转发和熔断、共享持久化、启动检查、两套数据库的迁移、调度登记、模型缓存、监控与文档。对照现有演示脚本和测试的用途。 |

结论以仓库生产源码、SQL、配置和既有任务为依据。A1、A2 还用仓库实际查询和合成数据在 H2 PostgreSQL 兼容模式复验。本次没有操作真实账号或资料、发布技能、调用模型或演练生产故障。以下“验收”均是改造后的判定条件。覆盖产品主流程和共享模块，不代表对每条分支完成运行验收。

## 优先顺序

1. **A1 审计链路串记录。** 查 A 时可能带出 B 的记录，直接影响管理员对一次故障的判断。
2. **C1、C2 聊天卡住与停错轮次。** 用户需要知道“是否还在等我确认”和“到底停了哪一轮”。
3. **K1、K2 资料回执与恢复。** 优先避免已登记文件再次被登记，以及清理长期显示待核实却无处理出口。
4. **M3、M6 换号与配置生效。** 迟到的旧登录请求可能改变新登录状态；同一供应商轮换密钥后，聊天和测试可能使用不同配置。
5. **D1 建库升级。** 若近期要迁移服务器，先处理数据库版本顺序和执行记账，否则应用代码正确也可能无法启动。

## 一、聊天、确认与定时执行

### C1　刷新后提示“中断，请重发”，后端却仍在等原确认

普通轮次等待确认时会留下共享开始标记和确认快照，并释放租约。历史投影根据标记与租约判断中断，普通新提问又会被仍待确认的快照拦住。定时执行历史已有单独重建确认卡的路径。见[ChatService.java L163](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L163)、[ChatService.java L332](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L332)、[ChatService.java L900](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L900)、[SessionTranscript.java L130](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L130)和[ScheduledChatHistory.java L38](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L38)。

**推荐**由会话服务根据同一轮的有效确认、运行状态和租约向实时及历史页提供相同的可执行动作。**小改**在判中断前检查同轮可消费的快照，恢复现有确认卡。**验收**同节点刷新、换节点、已过期、已领取后节点退出分别得到正确操作。最后一种沿用已决定的重新发起任务与确认。

### C2　“停止”和“续看”可能选到旧轮次，受理就显示“已停止”

入口传会话号。服务优先取本节点缓存的轮次，只有为空才查共享活动标记。已结束的旧轮可以留下轮次号；若新轮在另一节点，旧节点可能签发旧轮的券或向旧轮发停止信号。停止请求有回执也不能证明远端已终止。见[ChatService.java L374](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L374)、[ChatService.java L467](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L467)、[ChatSession.java L94](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/ChatSession.java#L94)和[ChatView.vue L474](../../web/src/views/ChatView.vue#L474)。

**推荐**请求带用户正在看的轮次，服务端核对会话归属与当前共享轮次，分别返回已受理、已终止、已结束或已切换。**小改**先校对共享标记，界面先显示“已请求停止”。**验收**两节点各运行过一轮，旧标签页迟到停止、续看及停止期间新轮接管均只影响目标轮次。

### C3　空历史、读取失败、连接断开与后台失败混用

部分历史读取异常被降为空标记或空正文。界面会重建历史，流中断且缺少结束事件时又把轮次写为 error。真实执行可能仍在继续。见[SessionCatalog.java L93](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L93)、[SessionCatalog.java L153](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L153)、[ChatView.vue L227](../../web/src/views/ChatView.vue#L227)和[turn.ts L221](../../web/src/lib/turn.ts#L221)。

**推荐**分开历史读取状态、运行状态和订阅状态。断线先续接原轮，读取失败保留上次成功内容。**小改**历史查询失败返回明确错误，前端只在成功后替换列表。**验收**确实没有历史、正文暂不可读、活动标记读取失败、断流后后台正常结束。

### C4　定时任务的“打开原回复”可能滚到另一条消息

计划历史传运行轮次的 `turnId`，聊天历史用 `scheduled-` 加执行记录编号作锚点。页面找不到目标直接滚到底。见[MyPlansView.vue L169](../../web/src/views/MyPlansView.vue#L169)、[ScheduledTaskMapper.xml L21](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L21)、[ScheduledChatHistory.java L73](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L73)和[ChatView.vue L268](../../web/src/views/ChatView.vue#L268)。

**推荐**后端提供稳定聊天消息引用，两处共用。**小改**由执行编号构造现有锚点，找不到提示无法定位。**验收**同一聊天有三期推送，分别打开首期、中间一期及确认后完成的一期。

### C5　修改或暂停计划，没有说清从哪一期生效

已入队的执行期次保存指令、名称及时间等快照，修改更新计划定义。已经领取、等待领取、尚未生成的期次可能采用不同指令。见[ScheduledTaskMapper.xml L38](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L38)、[ScheduledTaskMapper.xml L54](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L54)和[MyPlansView.vue L93](../../web/src/views/MyPlansView.vue#L93)。

**推荐**保留期次快照，记录对应的计划修订；变更回执说明生效起点及待领取期次如何处理。**小改**在修改、暂停与恢复回执中说明现有语义。**验收**修改前后各入队一期，暂停时同时领取、恢复后执行积压，历史能说明实际采用的指令。

### C6　工具失败在历史里可能显示成功，大小单位也不同

历史投影仅凭“是否挂起”选择 suspended 或 ok，并以 Java 字符串长度计数。实时适配器区分拒绝、失败、成功，计算 UTF-8 字节。见[SessionTranscript.java L183](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L183)和[PlatformToolAdapter.java L246](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L246)。

**推荐**实时和历史共用真实工具状态及大小单位。**小改**按已存框架状态映射，旧记录缺依据就显示未知或只显示字符数。**验收**成功、失败、拒绝、挂起、中文输出及旧记录。沿用已有摘要回放方式。

## 二、知识库资料与索引生命周期

### K1　服务端已经收下文件，浏览器点“继续”可能再次登记

每次 HTTP 上传由管理服务另发资料 UUID。一次服务调用可凭该编号对账；浏览器收不到回执时把当前文件放回待续传列表，再提交会得到新编号。同一请求重试可能被当成独立资料。见[KnowledgeDocumentService.java L45](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDocumentService.java#L45)和[useKnowledgeDocuments.ts L223](../../web/src/views/admin/useKnowledgeDocuments.ts#L223)。

**推荐**每个上传或替换动作在首次发送前产生稳定操作编号，续传和查询沿用；按用户、库、目标版本及文件标识或摘要核对，同请求返回原回执。**小改**失联的当前项显示“登记待核实”，仅续传确定没发出的后续项。**验收**登记后断开、双击继续、同名不同内容和换库。保留用户主动提交两份资料的既有重复处理规则。

### K2　部分清理任务进入“待核实”，常规扫描不会再领取

删除或重建先登记 `cleanupStep` 再执行外部清理。结果未知进入待核实，常规扫描对以上两种任务只挑 `cleanupStep` 为空者。可能长期阻塞该资料和整库删除。见[KnowledgeDocumentMaintenance.java L124](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDocumentMaintenance.java#L124)和[KnowledgeTaskMapper.xml L45](../../knowledge-service/src/main/resources/mapper/KnowledgeTaskMapper.xml#L45)。

**推荐**按登记的步骤、对象键或索引编号分别观测。已确认完成才推进，仍在执行就等待；无法观测须标明人工核实入口、所需依据、处理权限及最后核对时间。旧执行者不能覆盖新决定。**小改**先明确当前需要人工处理的原因及核对路径。**验收**尚未发出、已删但回执丢失、仍在写入、明确失败。保留结果未知时阻止冲突操作的规则。

### K3　用仅可存档的文件替换现行 PDF，会改变可检索内容

激活规则允许 `content_format IS NULL`，替换会尝试立即激活，界面允许选不同格式的文件。用只保留原件的附件替换现行 PDF，旧索引可能进入清理。见[KnowledgeVersionMapper.xml L4](../../knowledge-service/src/main/resources/mapper/KnowledgeVersionMapper.xml#L4)、[KnowledgeDocuments.java L173](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDocuments.java#L173)和[KnowledgeView.vue L338](../../web/src/views/admin/KnowledgeView.vue#L338)。

**推荐**区分“保存原件”与“发布为检索版本”，切换前列出将增加或失去的能力。新索引就绪或管理员明确接受仅存档后，再切换。**小改**跨格式降级前提示实际影响并确认。**验收**同格式替换、可索引的跨格式替换、仅存档替换及取消；保留项目已支持的普通文件版本。

### K4　“已满足检索配置”不等于此刻能查到这个版本

前端按索引字段筛选就绪，历史筛选的处理随分支而异；对外查询还要求生效版本和有效能力。已建过索引的历史版可能显示为满足配置。见[useKnowledgeDocuments.ts L94](../../web/src/views/admin/useKnowledgeDocuments.ts#L94)和[KnowledgeSearchMapper.xml L23](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L23)。

**推荐**知识库服务分别返回版本身份、能力索引状态、当前可检索性和允许动作，复用查询的真实判定。**小改**修正筛选并分开两列。**验收**现行／暂存／历史版本、停用库、关闭能力时，对照列表与真实查询可引用的版本。

### K5　目录修改与删除采用不同的并发规则

移除和恢复目录会检查 revision，编辑根路径和启停的更新没有同样的条件。两管理员可能相互覆盖。见[KnowledgeDirectoryAdmin.java L32](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDirectoryAdmin.java#L32)、[KnowledgeDirectoryMapper.xml L8](../../management-service/src/main/resources/mapper/KnowledgeDirectoryMapper.xml#L8)和[useKnowledgeDirectory.ts L43](../../web/src/views/admin/useKnowledgeDirectory.ts#L43)。

**推荐**所有目录配置写操作复用预期 revision，冲突返回最新版本并保留本地编辑。**小改**先给编辑端点补版本条件。**验收**两页分别改根路径和启停，一页先保存后另一页不能静默覆盖。

### K6　目录配置没变，扫描过的文件可能已换内容

扫描观察路径、大小与修改时间，导入只带相对路径和目录配置 revision。页面对默认选中格式的说明也与实际支持的 Markdown 等格式不同。见[KnowledgeDirectory.java L37](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDirectory.java#L37)、[KnowledgeDirectoryController.java L42](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeDirectoryController.java#L42)、[useKnowledgeDirectory.ts L59](../../web/src/views/admin/useKnowledgeDirectory.ts#L59)和[KnowledgeView.vue L273](../../web/src/views/admin/KnowledgeView.vue#L273)。

**推荐**导入引用所选扫描项，核对来源版本及文件属性；需严格匹配时对实际读取内容校验摘要。格式说明与默认勾选由同一清单生成。**小改**携带大小与修改时间，改变则提示重扫，并说明同大小同时间的局限。**验收**扫描后换文件、改目录、同名同大小及 Markdown。与暂缓的整批后台调度相互独立。

### K7　LightRAG 能认出重复资料，但丢失该回执后可能找不回结论

索引路径可以按追踪编号确认 B 是重复资料；查询状态和恢复主要以 B 的主文档键定位。若只留下 B 自身的重复记录，现有恢复分支可能持续待核实。见[app.py L176](../../lightrag-service/app.py#L176)、[app.py L284](../../lightrag-service/app.py#L284)和[RelationIndexing.java L46](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/RelationIndexing.java#L46)。

**推荐**适配服务按工作区和本资料标识统一查询主记录及该资料的重复记录，Java 核对任务归属后登记确实的结果。**小改**主键未找到时补查本资料的重复记录。**验收**A、B 同文，丢 B 回执后恢复，B 标重复，A 的原索引可用，B 不引用 A 的索引。

### K8　归档后的人工操作在页面和业务入口有不同边界

界面按库状态隐藏人工删除或切版，部分服务入口核对库状态；人工删除、手动切版的一些决定点只检查资料状态。旧页面、并发归档的管理请求会走这些路径。此项是已授权操作的状态约束。见[KnowledgeView.vue L348](../../web/src/views/admin/KnowledgeView.vue#L348)、[KnowledgeDocumentController.java L42](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeDocumentController.java#L42)、[KnowledgeDeletion.java L19](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDeletion.java#L19)和[KnowledgeVersionMapper.xml L4](../../knowledge-service/src/main/resources/mapper/KnowledgeVersionMapper.xml#L4)。

**推荐**人工资料命令在短事务内核验库生命周期及目标版本，整库清理凭工作任务另行执行；定义归档前已受理的任务还可登记哪些结果。**小改**先给两个手工入口补库状态核对。**验收**两窗口同时归档和操作资料，后台整库清理仍能推进。

## 三、身份、授权、技能与模型配置

### M1　“授权已保存”与“现在可以调用”是两个状态

角色页可给停用资源保存某些单项授权，批量新增又排除停用接口；实际网关按启停、角色和专属技能裁决。已勾选的资源可能仍不能执行。见[RoleGrantView.vue L158](../../web/src/views/admin/RoleGrantView.vue#L158)、[JdbcRoleApiAdminRepositoryMapper.xml L26](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcRoleApiAdminRepositoryMapper.xml#L26)、[JdbcRoleSkillAdminRepositoryMapper.xml L26](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcRoleSkillAdminRepositoryMapper.xml#L26)和[AuthorizedInterfaceCatalog.java L39](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L39)。

**推荐**保留预配置能力，统一返回“配置授权、有效资格、即时可用状态及原因”，让单项与批量按相同规则预览。**小改**勾选标为“已配置”，停用时写“启用后生效”。**验收**普通接口、专属技能、停用后配置、归档、恢复及撤权；不会因管理页显示可见就放行。

### M2　修复停用技能时，可能需要先让有问题的旧版重新上线

停用状态可以编辑草稿，发布要求技能处于 active；若目的是修复旧版，先启用会给已授权用户留出调用旧版的窗口。见[SkillDraftService.java L223](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L223)、[JdbcSkillRepositoryMapper.xml](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcSkillRepositoryMapper.xml)和[SkillView.vue L145](../../web/src/views/admin/SkillView.vue#L145)。

**推荐**把发布版本指针与启停状态分开，停用时可发布新版本并继续停用，再明确启用。**小改**增加原子“发布此版本并启用”，仅成功时切换。**验收**修订发布前后用既有授权核对可见版本；失败回滚，归档仍只读，历史审计保持可查。

### M3　退出或换号后，旧刷新请求仍可能改变当前登录状态

浏览器刷新成功即应用凭据，失败可清除登录；退出先清本地再请求服务端撤销。若旧请求晚于退出或新账号登录返回，可能恢复旧状态或把新登录清掉。服务端使用轮换的刷新凭据。见[auth.ts L58](../../web/src/stores/auth.ts#L58)和[AuthService.java L75](../../management-service/src/main/java/com/djzy/assistant/management/service/AuthService.java#L75)。

**推荐**在浏览器给每次登录分配身份世代，刷新、退出及在途请求只可更新所属世代，换号时取消旧请求。服务端保持轮换与撤销，单独检查撤销与已在途轮换的关系。**小改**应用或清除前比较启动刷新时的令牌与身份世代。**验收**同一页面模拟迟到成功、迟到 401、先退出再登录新账户；旧结果不能恢复旧身份或清除新身份。

### M4　接口 B 的影响面板可能显示之前选中 A 的角色和技能

打开详情会并行查询关联项，完成时直接回写页面。快速关闭 A 再打开 B 时，先发后至的 A 请求可能覆盖 B 的依赖和加载状态。见[ApiView.vue L47](../../web/src/views/admin/ApiView.vue#L47)。

**推荐**由管理后端针对明确的 endpointCode 生成一致的影响视图，界面按请求世代和接口编码匹配。**小改**丢弃已过期详情请求，包括其错误和加载标志。**验收**人为控制 A/B 返回倒序及 A 失败，B 始终只显示 B 的数据再允许操作。

### M5　“测试当前输入通过”不等于这组配置能按原样保存

临时模型测试和管理保存各做一次校验，模型名长度分别可到 160 和 128，地址的校验方式也不同。编辑保存可留空以沿用原密钥，未保存配置测试却要求提供密钥。见[ConfiguredModelProvider.java L55](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L55)、[LlmProviderAdminService.java L121](../../management-service/src/main/java/com/djzy/assistant/management/service/LlmProviderAdminService.java#L121)和[LlmView.vue L241](../../web/src/views/admin/LlmView.vue#L241)。

**推荐**两条路径共用业务配置校验与规范化，回执写明测的是当前输入还是已保存版本。仅向原配置原目标使用原密钥，换地址须提供适用于新地址的凭据。**小改**统一长度、地址校验，调整留空密钥时的按钮和说明。**验收**129 字符模型名、无效地址、保留或轮换密钥、切换目标地址，测试和保存对同一输入解释一致。

### M6　模型连接测试已通过，聊天仍可能使用旧地址或旧密钥

测试现读数据库配置。已构建 Agent 的缓存键使用供应商标识、适配器、模型及思考设置等，未包含连接地址或配置修订；在同名模型、相同工具集等缓存条件不变时可能重用旧客户端。见[ConfiguredModelProvider.java L44](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L44)、[ConfiguredModelProvider.java L90](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L90)、[AgentscopeRuntimeAdapter.java L221](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L221)和[JdbcLlmProviderStoreMapper.xml L18](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcLlmProviderStoreMapper.xml#L18)。

**推荐**持久化非敏感配置修订。一次装配取同一配置快照，缓存键带修订，客户端由这份快照构造；在途轮次继续用已装配版本，后续轮次按新版本。**小改**先实现按修订失效缓存，并区分界面的“配置已保存、测试版本、运行版本”。**验收**两台已预热的 Agent，只改同一供应商的地址或密钥，检查后续调用生效及在途行为；日志只记录版本和脱敏标识。

### M7　切换生效供应商同时变更两条记录，审计只突出新选择

启用 B 时存储层会停用 A，管理服务主要记录本次操作的目标 B；查看 A 的变更过程时难以解释它为何停用。见[JdbcLlmProviderStore.java L75](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcLlmProviderStore.java#L75)和[LlmProviderAdminService.java L65](../../management-service/src/main/java/com/djzy/assistant/management/service/LlmProviderAdminService.java#L65)。

**推荐**以一次“生效供应商从 A 切换到 B”的配置动作记录前后有效值和请求编号，保留被修改字段的审计。**小改**补受影响旧条目的启停记录并用同一请求编号关联。**验收**切换、重复设置同一条、保存失败回滚；审计与实际生效项一致，绝不记录密钥正文。

## 四、审计、执行统计与故障判断

### A1　查单条链路时会混入同一窗口的其他记录

按 requestId 查时，权限查询拿到空 traceId；只给 traceId 时，数据访问查询拿到空 requestId。动态 SQL 会省略空过滤条件，窗口内其他请求便会进入该段。页面从请求编号进入就涉及这条路径。**SQL 复验**在同窗放 A、B 两组记录，只给一种编号时，相应段查到两组。此结论涉及管理员看到的链路归属。见[AuditView.vue L87](../../web/src/views/admin/AuditView.vue#L87)、[JdbcAuditQueryRepository.java L133](../../management-service/src/main/java/com/djzy/assistant/management/audit/JdbcAuditQueryRepository.java#L133)和[JdbcAuditQueryRepositoryMapper.xml L36](../../management-service/src/main/resources/com/djzy/assistant/management/audit/JdbcAuditQueryRepositoryMapper.xml#L36)。

**推荐**先解析请求、工具调用、轮次及链路的可靠关联，再按每段正确的键查询；分段标记已关联、无法关联或分页未取全。缺某个键就留该段未知。**小改**缺键时跳过相应查询并提示，双键关联不一致时拒绝拼接。**验收**同一时间窗两条请求，单键、双键、冲突键及不存在的键均不会把无关记录拼进来。

### A2　当前统一接口调用可能统计为零，成功也可能被计入失败

工具名已统一为 `call_interface`，接口计数及链路对账仍识别历史 `iface_*`。SQL 复验仅有一行 `call_interface` 时接口调用数为 0。另一个静态路径是框架成功状态可记录为 `success`，失败统计却以“不等于 ok”计数；需用真实事件核定受影响记录。见[JdbcAuditQueryRepositoryMapper.xml L105](../../management-service/src/main/resources/com/djzy/assistant/management/audit/JdbcAuditQueryRepositoryMapper.xml#L105)、[JdbcAuditQueryRepository.java L152](../../management-service/src/main/java/com/djzy/assistant/management/audit/JdbcAuditQueryRepository.java#L152)、[AgentscopeEventTranslator.java L81](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeEventTranslator.java#L81)和[PlatformToolAdapter.java L250](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L250)。

**推荐**在工具结果事件持久化稳定的工具种类、接口编码、调用标识、规范化执行状态；按请求比较授权、下发与业务执行三层事实。历史无法归类者保留未知。**小改**兼容新旧工具名和实际成功值，详情工具不计为业务执行，未送达下游的授权拒绝单列。**验收**新旧命名、详情、成功、拒绝、失败、同轮重复调用和因确认尚未执行。

### A3　授权允许、下游超时会同时进入“允许”和“拒绝”统计

网关在转发前记 allow，遇传输故障再记带 DOWNSTREAM 原因的 deny。记录器能保留两笔决定，监控按 DENY 汇总时会混入实际已通过授权的请求。见[GatewayDataController.java L201](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L201)、[PermissionAuditRecorder.java L48](../../gateway/src/main/java/com/djzy/assistant/gateway/web/PermissionAuditRecorder.java#L48)和[JdbcAuditQueryRepositoryMapper.xml L84](../../management-service/src/main/resources/com/djzy/assistant/management/audit/JdbcAuditQueryRepositoryMapper.xml#L84)。

**推荐**同一请求分别记录授权结果和业务执行结果，外部回执丢失还可记录结果未知，监控按对应维度统计。**小改**历史先按 reason 区分“权限拒绝”和“转发失败”，保留原始记录。**验收**有权但超时、无权直接拒绝、获准且成功，三个场景能各自回答“是否有权”和“是否已执行”。

### A4　没有采集到用量，也可能在汇总里显示成零

SQL 使用 `coalesce(sum(...),0)`，无法区分没有样本、字段全空和实测为零。仓库已把扩大模型用量采集列为暂缓。见[JdbcAuditQueryRepositoryMapper.xml L93](../../management-service/src/main/resources/com/djzy/assistant/management/audit/JdbcAuditQueryRepositoryMapper.xml#L93)和[AuditView.vue L205](../../web/src/views/admin/AuditView.vue#L205)。

**推荐**返回覆盖时间窗、可用样本数和聚合值，界面区分未采集、部分采集、实测为零。**小改**无有效样本显示“暂无可核实数据”。**验收**空表、全空、部分有值及确实为零。不要求重开 H-15 或新建观测系统。

### A5　同轮多次调用同一工具时，缺失参数的回放可能拿到另一笔参数

当前 AgentScope 译码一般用 `toolCallId` 带回对应入参，事实表优先使用结果事件自带的参数。批次内的后备关联却以“轮次＋工具名”存一份参数。若结果事件缺参数且同批有两次 `call_interface`，不能靠工具名判定属于哪次；跨批次也未必能补齐。见[AgentscopeEventTranslator.java L75](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeEventTranslator.java#L75)和[JdbcAgentEventFactWriter.java L75](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcAgentEventFactWriter.java#L75)。

**推荐**使用稳定调用 ID 关联开始与结果，保留缺参数状态，兼容旧版事件。**小改**缺唯一关联时不要借用同名调用的参数。**验收**同轮连续或并行调用同一工具、分批落库、旧事件缺 ID；任何无法证明的入参都不会被归到错误请求。

## 五、数据库、对象存储、调度与部署

### D1　“按仓库迁移脚本初始化”有两种执行顺序

本机 PowerShell 按数字版本排序；Compose 把 `V*.sql` 原样挂进 PostgreSQL 镜像初始化目录，交由镜像枚举文件。文件名顺序无法保证数字版本顺序。`V13` 需要 `V2` 建立的审计表，仓库的本机部署说明也记录了这一依赖。初始化目录仅在新数据库卷生效，旧卷升级还有另一条路径。本次未启动空数据库容器。见[docker-compose.yml L24](../../deploy/docker-compose.yml#L24)、[apply-migrations.ps1 L69](../../deploy/local-windows/apply-migrations.ps1#L69)、[V13__api_route_identity.sql L52](../../deploy/migrations/V13__api_route_identity.sql#L52)和[README.md L176](../../deploy/local-windows/README.md#L176)。

**推荐**新库、已有库、Windows 与容器使用同一版本化迁移入口和执行历史；业务应用启动前核对所需最低版本。**小改**Compose 只挂一个按数字排序的初始化入口，已有卷显式执行升级。**验收**空 PostgreSQL 卷、原生空库、指定旧版本三条路径，比较最终表、约束、种子及版本清单。已有部分初始化的库先盘点，不能默认重建卷。

### D2　迁移脚本已经执行，不一定已经记账；预览也可能写一张表

本地脚本以文件名记录成功。运行 SQL 文件与写入迁移记录使用两次 psql 调用，`ON_ERROR_STOP` 会停止后续语句，但本身不提供整文件回滚。两步之间中断可能重跑已生效的 DDL。用于判断是否需要执行的 tracking 表在检查 `WhatIfOnly` 前创建。见[apply-migrations.ps1 L62](../../deploy/local-windows/apply-migrations.ps1#L62)和[apply-migrations.ps1 L79](../../deploy/local-windows/apply-migrations.ps1#L79)。

**推荐**复用 D1 的统一迁移入口，提供执行互斥、数字版本和校验和；可事务化的变更与版本登记同一事务，不能入事务的步骤独立定义恢复判据。预览只读。**小改**先修本地执行及记账的事务边界，预览用只读判断处理未初始化库。**验收**中途报错、DDL 完成后中断、两个发布进程同时运行、已应用历史脚本被编辑、全新库预览，各有可解释结果。

### D3　“全部就绪”可能只证明部分服务可访问

本机脚本确实验证登录、建会话及未签名请求被拒，也会单独警告可选组件缺配置，但末尾仍可出现“全部就绪”。Python 服务的 `/health` 在启动完成后返回 ready，Java 调度器用 HTTP 200 决定是否继续。这能证明进程响应，不能证明指定库有可查数据、图存储正常或 XXL-JOB 已触发任务。LightRAG 的启动阶段本身已有本地 embedding 初始化，不应重复跑模型当探针。见[start-local.ps1 L404](../../deploy/local-windows/start-local.ps1#L404)、[start-local.ps1 L482](../../deploy/local-windows/start-local.ps1#L482)、[start-local.ps1 L557](../../deploy/local-windows/start-local.ps1#L557)、[app.py L68](../../lightrag-service/app.py#L68)、[app.py L52](../../pageindex-service/app.py#L52)和[InternalModelClient.java L30](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/InternalModelClient.java#L30)。

**推荐**按启用的部署能力报告“未配置、进程存活、依赖就绪、最近一次业务核验及时间”；调度登记、执行器是否在线和真实成功执行单列。聊天可用不被可选索引服务拖累。**小改**调整汇总文案，逐项打印实际完成的探测并标注未经验证的功能。**验收**缺模型、缺一个检索组件、执行器离线、健康服务空库、仅 noop 演示模式时分别给准确结果。

### D4　业务数据已迁移、调度入口已登记、知识可检索是三个不同交付结果

已有手册分别说明 PostgreSQL 的计划与执行记录、对象存储报告和 XXL-JOB 的 MySQL 配置。登记脚本能创建缺失任务，并不会据此还原源环境的执行频率或启停设置。PageIndex 另用每库索引目录；LightRAG 依赖 PostgreSQL 图、向量与文档状态及匹配的本地 embedding 环境。只核对业务库中的“已建索引”或执行器组存在，不能证明恢复后能检索或投递。见[README.md L15](../../deploy/xxl-job/README.md#L15)、[README.md L43](../../deploy/xxl-job/README.md#L43)、[agent-scheduled-task-job.sql L8](../../deploy/xxl-job/agent-scheduled-task-job.sql#L8)、[app.py L85](../../pageindex-service/app.py#L85)和[app.py L119](../../lightrag-service/app.py#L119)。

**推荐**维护一份跨存储迁移清单，列每项权威来源、备份／可重建方式、依赖版本和验收；按一致切点迁移，目标先禁调度，核对配置、存储与索引后再切流。定制频率和停用状态按旧环境还原。**小改**把已有分散手册串成一次核对表。**验收**一个原件、两种索引各查一题、一条自定义且另有一条停用的调度、一次报告下载；源与目标不会同时投递同一期。

### D5　“可重试的读操作”还隐含不同的成本与超时预算

一般读请求可重试。知识检索虽然也标为读，网关按特定编码另定单次 130 秒，Agent 侧按同一编码设 140 秒；写操作禁止自动重发。增加类似昂贵读取或修改某边超时时，需要同时理解两处特例。熔断当前按网关实例、接口记连续失败，冷却到期允许请求；它不证明所有副本都观察到同一状态。见[HttpDownstreamClient.java L65](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java#L65)、[GatewayToolPlane.java L261](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L261)和[CircuitBreakerRegistry.java L36](../../gateway/src/main/java/com/djzy/assistant/gateway/core/CircuitBreakerRegistry.java#L36)。

**推荐**在可信程序配置中为业务操作定义执行预算与重试资格，由调用链传递剩余预算，明确哪些超时只代表调用方结束等待。网关保留执行裁决和实例级熔断；模型只需知道下一步能否安全重试。**小改**先统一两处知识检索策略来源，其他接口依旧使用现有默认，日志报告本次尝试数与超时阶段。**验收**普通读取短暂故障、昂贵读超时、写回执丢失，分别核对下游实际次数。无需为本项引入注册中心或更换网关框架。

### D6　两种存储实现的“文件不存在”不完全同义

S3 适配器区分未找到和失败。本地适配器的 `exists` 使用 `Files.isRegularFile`，无法确定属性时也可能返回 false；本地 `openStream` 本身已能区分未找到与 I/O 异常。资料登记和部分恢复逻辑使用存在性检查，恢复还有列表复核。不能把单次 false 升格为文件确定丢失，再做冲突操作。见[ObjectStorage.java](../../common/platform/src/main/java/com/djzy/assistant/common/storage/ObjectStorage.java)、[LocalFileObjectStorage.java L92](../../common/platform/src/main/java/com/djzy/assistant/common/storage/LocalFileObjectStorage.java#L92)、[S3ObjectStorage.java L145](../../common/object-storage/src/main/java/com/djzy/assistant/common/storage/s3/S3ObjectStorage.java#L145)、[KnowledgeDocuments.java L82](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDocuments.java#L82)和[KnowledgeTaskRecoveryJob.java L86](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeTaskRecoveryJob.java#L86)。

**推荐**存在性查询统一“已找到、确定不存在、暂无法核实”三种语义，可沿用 false 加类型化异常。业务只在确定不存在且符合现有任务规则时补做。**小改**本地实现按属性读取，只将明确的不存在映射为 false，读取失败显式报告。**验收**两种实现各覆盖确定不存在、可读、存储异常，未知时保留原任务与原文。

## 六、设计取舍和实际交付顺序

**统一方案不需要新建一个统管全项目状态的服务。** 每件事交给已经拥有事实的模块：会话服务认轮次和确认，知识库认资料版本及操作，网关认授权和转发，业务服务认执行效果，审计按标识连接事实。界面显示这些结果与可以采取的下一步。拆成独立维度的地方只限实际出现分歧的情况，已有共享状态、任务表、审计表、MyBatis XML 和 XXL-JOB 均可复用。

| 批次 | 首先要能证明什么 | 本批交付 |
|---|---|---|
| 第一批 | 用户当前看到的记录、轮次和账号确实是所操作的对象 | A1、C1、C2、M3；优先修可复验的不正确查询和阻塞用户的状态。 |
| 第二批 | 资料重试、清理及版本切换有明确结论；配置变更知道何时生效 | K1、K2、K3、K7、K8、M2、M6，连同 T1-50 的错误回执要求处理。 |
| 第三批 | 历史、筛选、统计、报告链接及配置预览能准确解释已发生的事实 | 其余 C、K、M、A 项，可按关联页面逐项交付，避免一次改变全部接口。 |
| 部署批次 | 换服务器后能够从空库或备份恢复并验证关键能力 | D1–D4 优先于真实迁移；D5、D6 随调用及存储改动落地。 |

优先级为审查建议。每项的小改适合先消除误导，涉及正确关联、并发归属及恢复调查的项目还须验证真实持久化状态；改按钮文字不能替代修正底层判断。本次不重新启动已暂缓的模型额度验收、沙箱节点并发控制、PageIndex 无元数据残留清理、面向所有外部写操作的对账系统或新增回归脚本。实现时按上述场景做必要验收，再更新对应主线状态。
