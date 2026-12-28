# 授权、项目与业务系统接入调研

[返回总览](product-research.md) · [候选需求](product-improvement-proposals.md)

核对基线为 `c10dac5`，项目依赖 [AgentScope Java 2.1.0-beta2](../../pom.xml#L34)。下文将当前行为、官方设计和建议分别说明。例子与验收项供评审，本轮未变更权限、连接医院环境或调用模型。

## 11 权限诊断

**要回答的问题**　李医生可以在聊天中问绩效，为什么计划里没有“定时任务管理”？管理员看到角色已授权，为什么仍有接口用不了？

**已有依据**　[角色页](../../web/src/views/admin/RoleGrantView.vue#L30)解释单个角色的授权来源。[授权服务](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L80)合并角色直配、技能绑定与功能权限。带技能编码调用时另查该技能能否触发和是否绑定目标接口。网关的[后台身份规则](../../gateway/src/main/java/com/djzy/assistant/gateway/scheduled/ScheduledGatewayIdentity.java#L81)会隐藏内置管理技能。[依赖目录](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L109)已经区分停用、目录不可用和可用。[实际执行](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L150)还会检查限速、接口状态、授权和契约版本。因此，当前能看到接口只说明满足了目录条件。

**参考**　[Azure RBAC 的 Check access](https://learn.microsoft.com/en-us/azure/role-based-access-control/check-access)从目标资源进入，选取人员，列出本范围和继承的授权。可借鉴“指定用户和资源，再解释来源”的交互。数据助手有自己的角色并集及专属技能规则。

**统一方案**　让管理服务提供只读诊断，要求操作者具备明确的管理权限并记录审计。输入目标账号、目标能力、实时或定时场景、可选技能路径。复用授权服务和网关已有判定，输出带时间的分项说明。管理端不生成目标用户令牌，不替用户调用任何业务接口。

| 诊断层 | 给有权查看的人显示什么 | 可采取的动作 |
|---|---|---|
| 调用场景 | 定时执行不提供内置管理技能 | 回到实时聊天操作，避免反复给角色加权 |
| 授权来源 | 角色甲直配、技能乙授予，或带技能丙调用时缺少对应绑定 | 定位实际需要核对的角色或技能 |
| 服务状态 | 已配置但停用、已授权但目录读取失败、授权数据暂不可核实 | 分开处理停用、服务故障和授权查询故障 |
| 数据范围 | 能调用接口，具体范围由业务服务按可信身份查证 | 另查知识库权限或按原请求编号查业务审计，不推断可见的患者或科室 |

**小改与建议**　先复用依赖状态给本人显示已获授权部分的自检结果，面向普通用户隐藏未获权的资源及他人角色。管理员需要排查多角色来源时再做跨账号入口。若问题是“昨天为何失败”，按当时请求和审计记录解释，当前状态只能辅助判断。诊断不能作为后续执行凭据。

**验收与待定**　同一用户分别测试直调、通过另一技能调用、后台任务调用和目录故障，四种情况应给出相符的原因。需确认能查看跨账号诊断的管理角色，以及允许展示角色名还是仅展示来源类型。

## 12 技能发布影响

**已有依据**　[发布对话框](../../web/src/views/admin/SkillDraftEditor.vue#L266)展示拟发接口、已有角色、移除项和文字变化。[发布事务](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L80)锁定草稿修订、复核接口并替换绑定。[实际判定](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L95)区分普通接口直调与指定技能调用。即使账号已有直调权限，技能新增绑定仍会改变它以该技能调用的资格。

**参考**　[AWS IAM Access Analyzer](https://docs.aws.amazon.com/IAM/latest/UserGuide/access-analyzer-custom-policy-checks.html)可以把拟修改策略与当前策略比较，突出新授予的访问。这里可直接复用本项目的授权关系，预览前后两个版本。

**例子**　普通技能“医生月报”新增一个普通导出写接口。甲、乙均有月报技能，甲已有接口直配，乙没有其他来源。假设账号、技能和接口均启用。

| 账号 | 直调资格 | 通过月报技能调用 |
|---|---|---|
| 甲 | 已有，保持不变 | 新增 |
| 乙 | 新增 | 新增 |

管理员应看到“新增直调资格 1 人，新增技能调用路径 2 人”。这两组人有交集，不能相加。写操作仍需遵循接口确认策略。移除绑定时要同样检查其他角色和其他技能是否仍授予直调资格。

**统一方案**　沿用 11 的授权解释，在同一份授权数据上仅替换待发布技能的绑定和预计生效状态，比较每个受影响账号的前后结果。普通接口和内置专属接口分开核对。按账号主键去重，批量读取角色及绑定，不能对每个人发起业务请求。预览注明计算时间和草稿版本，角色变化时提示可能已过期。若要求发布时人数精确一致，还需校验授权变更版本并在差异发生时刷新预览。发布保持现有短事务，线上权限由网关实时裁决。

**小改与建议**　先在已有预览中单列新增、移除、读写类型及是否确认。未完成有效权限比较前只显示涉及角色。涉及写接口较多时优先加上述两列人数，减少误判。无需增加额外业务审批环节。

**验收与待定**　用甲、乙样例正向添加和反向移除，再测多个角色重复授予、接口停用、预览后草稿变化和系统技能绑定限制。需决定预览是否允许查看具体人员，以及人数变化是否要求重新预览。

## 14 项目空间

**使用场景**　“绩效月报”涉及多个聊天、一份制度、一个个人技能和一条每月计划。用户希望从同一个地方打开它们。这里有两个独立需求，分别是整理资源和限制 Agent 可以记住的范围。

**已有依据**　[会话目录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L41)建立独立会话并登记归属。[沙箱快照](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SandboxSnapshots.java#L58)按账号、会话、类型及定时期次绑定。[本轮个人上下文](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L56)根据当前账号的记忆权限及临时模式决定跨会话读取。仅在侧栏增加项目筛选，模型仍可能按现有规则召回本人其他项目的历史。

**参考**　[ChatGPT Projects](https://help.openai.com/en/articles/10169521-projects-in-chatgpt)将文件、聊天和指令归在一起，共享项目使用项目内记忆。数据助手可以借鉴“把范围显示给用户”。项目成员资格、聊天可见性、业务资源授权分别判断。

**统一方案**　项目元数据和资源引用存 PostgreSQL。项目先限定为个人所有，资源仍由原会话、知识库、个人技能或计划管理。列表按账号和当前权限筛选，打开时复核，失权后不展示敏感名称。移出项目只解除归类，删除项目不级联删除原件或取消计划。若用户明确要求“仅本项目”，必须同时限制提示词加载、历史搜索及原文回读、跨会话摘要和自动学习的来源集合。已有混合来源的摘要不能直接带入；摘要只采纳范围内可回查的证据。跨项目移入聊天应提示原聊天可能含其他项目的原文。

**小改与建议**　先做个人侧栏归类与按项目筛选，明确显示“仅整理，沿用个人记忆范围”。这样能验证找回资料的价值，无需改动记忆提炼和共享工作区。需要隔离敏感资料时应先决定项目级记忆规则，再开放对应模式。团队协作另行讨论，不能借共享项目转授个人技能或接口。

**验收与待定**　同一账号建立两个项目，在项目 A 引用并随后失去某知识库的权限，确认入口、预览和取数都按当前权限限制。移除分类后原计划继续运行。若承诺范围隔离，用相同关键词检查项目 B 的摘要、历史检索及后续自动提炼均不含 A 的来源。先决定用户需要分类、严格记忆隔离还是团队协作。

## 15 聊天分支

**使用场景**　用户在第 4 轮拿到统计结果，第 5 轮按科室比较，现在想从第 4 轮改按医院比较。原聊天应保留，第 5 轮及之后的内容不应自动成为新分支的事实。

**已有依据**　[SessionJournal](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L52)按用户和会话打开原生线程，按消息编号和日志序号还原内容。[可见消息](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L65)包含消息、轮次、角色与正文。[回读入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L103)支持原话、段落定位和分页。直接使用父聊天的完整运行状态会把确认、工具状态等带入分支。

本机对依赖的 `agentscope-core:2.1.0-beta2` 用 `javap` 核对公开方法。所查 `ThreadJournalStore` 提供 open 和 list，`ThreadJournal` 支持按序号读取，`ThreadHistory` 提供 transcript。这三个入口均未暴露直接创建独立聊天分支的方法。尚未实测新分支写入，不据此断言其他版本或其他模块都缺少分支支持。

**参考**　[ChatGPT 项目中的聊天分支](https://help.openai.com/en/articles/10169521-projects-in-chatgpt)支持成员另开讨论。[LangGraph 的时间旅行](https://docs.langchain.com/oss/python/langgraph/use-time-travel)说明从检查点恢复会重新执行之后的模型调用、接口请求及中断。这是基于执行恢复实现分支的风险示例。数据助手的需求偏向保留可见历史和开始新问答。

**统一方案**　创建新会话，登记父会话、最后一条已完成的可见消息编号和截至该点的日志位置。按需读取允许范围内的可见文本，引用原消息，分支只追加自己的新消息。所有分支来源读取都检查本人归属、记忆权限、临时模式、排除规则和[清除时间](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L26)。回读和摘要要能定位到原消息并限制在分叉点内。没有跨会话权限或原话失效时，明确说明缺失。新分支不继承原来的执行租约、确认凭据、定时期次、工具原始参数、沙箱快照或写操作。重新查询和下载仍须授权。

**小改与建议**　先提供“引用这条回答新建对话”。用户看到准备引用的范围，系统保留来源引用，不把整段旧历史再次写成新消息。对未授权回查或临时模式禁用跨会话引入。完整分支还需防止历史搜索和自动记忆绕过分叉点，处理父会话后续消息与既有混合摘要的影响，成本明显更高。

**验收与待定**　父会话已有确认卡、已执行写入及后续修改时，从较早轮次开分支。原操作调用次数不变，确认卡不能在新会话处理，分支看不到未选轮次的自动摘要。明确用户想要“引用一轮”还是“严格还原到选定轮次”，父来源失效后要标出不可回查。

## 20 按任务选择模型

**使用场景**　后台提炼可否选择成本较低的模型，同时保留实时聊天的工具选择能力？内网允许处理医院数据的模型不可用时，能否把同一份病历转发给另一家供应商？两项决策应分开处理。

**已有依据**　[供应商表](../../deploy/migrations/V10__llm_provider.sql#L34)约束最多一行生效。[聊天准备](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L118)读取生效模型，供应商、适配器、模型、推理设置及修订时间组成模型标识，参与[运行时缓存](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L245)。还有四个容易漏掉的入口。

| 调用入口 | 当前行为 | 改造时需保证 |
|---|---|---|
| [对话记忆装配](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L190) | 按当前模型窗口裁量加载 | 本轮预算与实际执行使用同一份选型结果，避免选择后窗口变小 |
| [后台记忆](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L124) | 取当前模型，按窗口分段并预占用量 | 保留个人每日次数、Token 上限、进度和失权检查，模型切换后重新估算未读部分 |
| [技能与指标草稿](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L108) | 使用当前配置，另有指定配置的连通性测试 | 区分管理员测试与生产执行。测试入口不能让已停用配置自动接收真实数据 |
| [知识库内部调用](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/InternalModelClient.java#L40) | 知识服务自行读取生效配置，将所需连接信息传给内部组件 | 仅修改 Agent 侧无法覆盖此路径。索引与检索分别核对来源、模型及现有“未发送”判断 |

**参考**　[Microsoft Foundry 的模型路由](https://learn.microsoft.com/en-us/azure/foundry/openai/concepts/model-router)允许权衡成本与质量，[自定义部署](https://learn.microsoft.com/en-us/azure/foundry/openai/how-to/model-router)可限制候选模型。值得借鉴的是先限定可用集合，再比较效果。在线路由本身也涉及数据发送，不能在判断数据可发送范围前将问题交给外部分类模型。

**统一方案**　平台把“供应商可用”“默认模型”“每个用途可用的模型与数据边界”分开维护，按用途设置明确的默认项。聊天、定时执行、知识检索、后台提炼和草稿生成由各自可信入口标记用途。运行前先核验组织允许的数据去向、内容类型、工具调用与上下文能力，缺乏依据时限制发送。对话要考虑后续工具可能返回的业务内容，发送前再次检查实际载荷。程序从合规候选中选取配置，按同一修订计算预算并装配模型。模型仅处理业务问题，无法修改目标地址或凭据。没有合格候选则明确报错或保留后台进度，不自动换到未经允许的供应商。

**小改与建议**　先保留现有单一默认模型，用 13 的脱敏样例离线比较聊天和提炼质量、耗时与用量。有收益再先拆出一种用途，例如后台提炼。此时也要新增明确的可用状态与用途绑定，不能直接复用测试路径。跨供应商自动切换先不做，确认中的写操作尤其不能因模型失败而重发。

**验收与待定**　管理员确认各数据类别允许的处理环境、候选失效时能否切换及最低质量要求。模拟唯一合规模型不可用、切换配置、短窗口和工具结果含受限内容，检查未向其他模型发包、没有重复业务写入、学习进度保留。模型质量与成本要按实际样本评测，此处没有实测节省比例。

## 22 业务系统嵌入

**使用场景**　医生从院内“心内科 8 月绩效”页面打开助手。页面可以建议月份和科室，但即使浏览器传入“全院”，服务仍依本人身份和业务数据范围核验。

**已有依据**　[现有登录](../../management-service/src/main/java/com/djzy/assistant/management/web/AuthController.java#L33)走账号密码及刷新流程，[前端登录状态](../../web/src/stores/auth.ts#L4)按标签页管理。[现有聊天](../../web/src/api/agent.ts#L50)先发起一轮，取票后订阅回答。[网关](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L170)按可信身份复核接口授权，并在[转发前](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L211)校验需要的确认凭据、生成调用身份。H-07 的真实业务范围仍需业务系统落地，演示权限无法证明医院级隔离已完成。

**参考与边界**

- [OpenID Connect Core](https://openid.net/specs/openid-connect-core-1_0.html#IDToken)定义发行方和主体标识，[OAuth 安全最佳实践](https://www.rfc-editor.org/rfc/rfc9700.html#section-2.1.1)要求公共客户端使用 PKCE 保护授权码流程。[Microsoft Entra 的代表用户调用流程](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-on-behalf-of-flow)说明不同服务的令牌有各自受众。不能直接把医院业务系统的登录令牌转作助手的调用凭证。
- [MDN 的 frame-ancestors](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/Content-Security-Policy/frame-ancestors)说明嵌入时要校验每层父页面。[postMessage](https://developer.mozilla.org/en-US/docs/Web/API/Window/postMessage)建议发送时指定准确目标源，接收方核对来源窗口、来源域及消息结构。

**统一方案**　医院已有可信身份提供方时，由管理服务接入其认证，校验令牌签名、发行方、受众、时效及登录请求关联，再把发行方与稳定主体映射到平台账号主键。账号未绑定、已停用或多义时拒绝。复用平台登录与服务间授权链。受信任宿主可发送最小上下文，如页面类型、科室编码、统计月份。传入结构只填候选条件，显示在输入框上方并允许删除。涉及患者或敏感业务对象时只传短期、绑定本人和用途的上下文引用，由服务端复核后解析；不把凭据、病历或个人资料放入网址。页面文字按不可信数据处理。

嵌入页面仅允许登记的父站点，校验消息来源、浏览器窗口和字段集合，拒绝页面直接触发工具或批准操作。登录身份切换时清掉上一人的候选条件、票据与页面状态。取数仍经过网关及业务范围判断。跨域受限或浏览器存储不可用时提供独立打开入口。

**小改与建议**　先从院内系统打开独立助手页面，沿用现有登录，允许用户确认非敏感筛选项后再提问。先验证同一页面入口是否提高使用率，再决定是否接单点登录和嵌入式侧栏。独立页面也不能把参数解释为权限，敏感对象仍需服务端绑定及范围校验。

**验收与待定**　需要医院确认支持的身份协议、账号映射权威来源、宿主域名、可传字段和共享终端退出要求。验证换人登录、篡改科室、账号停用、来源站点不匹配、过期引用、跨区越权、原聊天恢复及浏览器拒绝嵌入。确保未越权取数，个人资料未进入地址栏或诊断记录。

## 第二轮调用核对

**结论**　将一个普通接口绑定到团队已有的平台技能，会让部分成员第一次获得该接口的直调资格。在下面的样本中，3 人新增了指定技能调用路径，其中 1 人同时首次获得直调资格，实际影响共 3 人。若用户只想[分享个人步骤](research-skills-quality.md#19-团队技能共享)，把步骤直接发布成带接口授权的平台技能会改变接收人的权限。

### 试验条件与方法

- 在提交 `c10dac5` 上用 JDK 21.0.2 通过标准输入执行 JShell。直接加载本机 `target/classes`。对照当前未改动的源码，以 `--release 21 -g -parameters -proc:none` 在内存重编译，下列五个顶层类的字节分别与加载文件完全一致。
- 使用项目的 [AuthorizationService](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L95)、[SystemFeature](../../common/platform/src/main/java/com/djzy/assistant/common/api/SystemFeature.java#L37)、[AuthorizedInterfaceCatalog](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L183)、[GatewayDataController](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L99)、[ScheduledGatewayIdentity 的技能可见性规则](../../gateway/src/main/java/com/djzy/assistant/gateway/scheduled/ScheduledGatewayIdentity.java#L81)。授权仓储、注册表、服务元数据均用内存数据，限速允许通过。给控制器传入模拟交互或定时身份，直接调用 `endpointCall`，记录返回状态、审计原因以及内存下游收到的次数和身份。
- 共 **46 次调用，17 次到达内存下游，29 次被拒绝**。逐次断言放行时仅转发一次且用户与调用者一致，拒绝时不转发。下游只计数并返回空对象。没有发出网络业务请求、连接数据库或调用模型。

### 普通接口的授权变化

前 30 次采用 5 人 × 3 个时点 × 2 条路径。模拟启用的只读接口 `doctor.performance`，先不绑定月报技能，再增加一条审核通过的绑定，最后移除同一条绑定。每格依次表示“不带技能直调 / 带月报技能调用”的控制器返回状态。还逐人校验了授权并集、目录可见性及两条路径的授权结论。

| 模拟人员及已有授权 | 绑定前 | 绑定后 | 移除后 |
|---|---|---|---|
| 甲，角色直配接口，也有月报技能 | 200 / 403 | 200 / 200 | 200 / 403 |
| 乙，两个角色都授予月报技能，无其他来源 | 404 / 404 | 200 / 200 | 404 / 404 |
| 丙，有月报技能，另一个技能已绑定该接口 | 200 / 403 | 200 / 200 | 200 / 403 |
| 丁，只直配接口，没有月报技能 | 200 / 403 | 200 / 403 | 200 / 403 |
| 戊，无相关授权 | 404 / 404 | 404 / 404 | 404 / 404 |

乙的两个角色只算一人。移除月报绑定后，丙仍可通过另一技能调用。丁即使能直调，指定自己没有的技能也会被拒绝。甲和丁的 403 在外部看起来相同，内部原因分别为“该技能未绑定此接口”和“本人不能触发该技能”。乙失去最后一个授权来源时，网关在[查找可访问接口](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L109)这一步就返回 404，尚未进入后续指定技能校验。因此管理员排查时需结合内部审计和授权来源，用户侧不能据 404 推断接口一定不存在。

### 另 16 次边界对照

| 条件 | 观察 |
|---|---|
| 丙移除月报绑定后，分别用另一技能、模拟个人步骤编码、后台直调 | 200、403、200。个人步骤编码无法充当普通平台技能授权。此处只验证网关接收该编码时的判断 |
| 戊在同一个组件实例中依次无权、加入直配角色、移除该角色 | 404、200、404。后续请求按当时读取的授权判断 |
| 己误配了定时管理接口直配及普通角色授予的内置技能，但没有功能权限 | 授权并集包含接口编号，内置技能不在可触发集合。直接调用 403，带正确内置技能调用 404，目录隐藏 |
| 给己增加定时功能权限，依次直调、带普通技能、交互带正确内置技能、定时执行带正确内置技能 | 403、403、200、403。交互目录可见，后台目录隐藏 |
| 保留功能权限但移除内置技能的接口绑定，随后恢复绑定并撤销功能权限 | 两次均为 404，直配记录仍在 |
| 甲有普通接口直配，先模拟停用，另一次用默认要求确认的写接口契约且不提供确认凭据 | 停用返回 404，缺少确认返回 403 并记录 `CONFIRM_REQUIRED`。写契约仅为模拟对照，真实医生绩效接口未修改 |

### 对 11、12、19 的建议和验收边界

1. **权限诊断**应分别显示授权来源、可触发技能、目录状态、调用场景和确认条件。只查看 `apiSet` 会将己的错误直配误报为可执行。跨账号详情限授权管理员看，本人的错误提示延续现有可见范围。
2. **发布预览**应按用户主键去重。把“首次可直调”“新增指定技能路径”“仍有其他来源”分别计数，同时展示去重后的影响人数。变更管理技能还要单验功能权限和场景，不能套用普通技能的并集规则。
3. **分享步骤**只提供内容和依赖建议。导入及使用时沿用接收人自己的[个人技能依赖检查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L167)，不得为分享自动新增角色绑定。若同时需要授予团队业务能力，则明确走平台技能发布及影响预览。

本轮验证止于组件调用。未验证真实认证、角色 SQL、发布事务、并发撤权、个人步骤导入、业务数据范围及审计落库。分享功能仍是候选方案。正式验收还应以受控测试账号验证接收人导入前后授权保持不变、撤权后再打开或执行会被阻断，以及已获接口权限的用户仍只能读取本人合法业务范围。

### 14、15 回查定位能否直接用于项目隔离和聊天分支

**实测最重要的区别。** 按消息编号从原聊天回查，读到了选中的提问、该轮回答和下一轮提问。消息编号是起读位置。当前入口没有“只读到此处”的参数，不能单靠消息编号实现严格的分支截止。

以下补充试验仍以 `c10dac5` 为基线。内存重编译核对了 `PersonalHistory`、`PersonalData`、`SessionCatalog`、`ConfiguredModelProvider`、`JwtUserContextResolver` 五个顶层类，与加载的本地字节码一致。各组试验相互独立，次数不计入前面 46 次网关调用。

通过反射调用包内的 [PersonalHistory.history](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L103) 共 10 次。使用实际的[跨聊天规则](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L83)和[会话存在判断](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L49)。用 Mockito 提供归属、共享状态、临时模式、排除轮次、可见消息和摘要来源。依据[排除查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L67)在原聊天排除已撤回轮次，跨聊天时再排除私密轮次。模拟清除时刻为 100，构造 8 条消息。以下 403 和 404 为方法抛出的业务异常状态。

| 输入或操作 | 观察 |
|---|---|
| 在原聊天读取 | 返回 7 条，仅排除撤回轮次。清除前、恰好清除时、时间缺失和私密轮次仍能在原聊天读取 |
| 从本人另一个普通聊天读取 | 剩 3 条，依次是选中的提问、该轮回答、下一轮提问。时间不明或不晚于清除时刻的消息均被过滤 |
| 跨聊天指定上述提问的 `messageId` 且 `before=0` | 同样返回 3 条，包含下一轮 |
| 跨聊天指定摘要日志号，模拟来源横跨清除前、撤回、私密、选中提问及下一轮 | 返回选中的提问和下一轮提问。摘要来源也要与当前可读范围取交集 |
| 跨聊天点名私密消息 | 404 |
| 当前聊天为临时模式、用户关闭记忆、没有记忆功能授权，分别跨聊天回读 | 3 次均为 403 |
| 归属匹配但共享状态缺失、状态存在但归属不符 | 2 次均为 404，均未读取正文 |

**对设计的影响。** 项目分类可以先沿用个人记忆范围。若承诺隔离，必须在服务端筛选允许的来源会话。严格分支还要限定截至选定位置的原消息集合，搜索、分页续读和摘要展开都要复核。这里验证了回读组件，未实际执行归属 SQL、日志读取、跨项目隔离或分支创建。

### 20 当前模型选型接受哪些输入

在内存中替换供应商配置仓储，调用 [ConfiguredModelProvider.prepare](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L118) 5 次。对照分组只检查准备出的模型标识，未调用构造模型的延迟函数，未发送推理请求。

| 试验 | 观察 |
|---|---|
| 第 1 次使用默认请求，第 2 次额外提供模拟属性 `purpose=scheduled`、`providerId=other`、`model=new` | 两次仍是同一生效模型和相同标识。这些属性是试验输入，当前没有按用途选型的约定 |
| 第 3 次启用 `enableThinking`，第 4 次仅更改配置修订时间 | 模型标识两次都变化，分别体现推理设置与修订时间 |
| 第 5 次仓储返回无生效项 | 抛出 `NoModelConfiguredException`。5 次均各读一次生效配置，未读取连接测试配置 |
| 另向[窗口判断](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L84)分别提供模拟模型窗口 65536、0、-1 | 得到 65536、8192、8192。8192 是元数据缺失时的估计，不能据此证明真实模型容量 |

因此新增用途分配时，应显式连接[个人上下文预算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L190)与[本轮模型准备](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L225)，确保采用同一配置修订。未验证真实供应商、切换并发、质量、成本或用途隔离。

### 22 页面传来的账号能否替代平台登录

用内存请求直接调用 [ScheduledGatewayIdentity.resolve](../../gateway/src/main/java/com/djzy/assistant/gateway/scheduled/ScheduledGatewayIdentity.java#L38) 的普通登录路径，内部使用现有 [JwtUserContextResolver](../../common/web/src/main/java/com/djzy/assistant/common/web/auth/JwtUserContextResolver.java#L31)。令牌校验和账号状态用内存替身，预设只有模拟平台凭据对应甲。5 次请求均携带模拟页面参数“账号乙、全院、交互 Agent 标记为真”。

1. 仅有页面参数或附加无法被平台识别的凭据，两次均未解析出身份。
2. 有效平台凭据解析为甲，页面传入的交互标记没有生效。另一次附加服务端已验签调用方属性，仍为甲，此时才设置交互标记。
3. 保留同一凭据与服务端属性，将甲设为停用，未解析出身份，也未设置交互标记。

这组对照仅说明现有请求解析如何区分登录身份、服务端属性与页面参数。科室数据范围仍需业务服务复核。未验证签名算法、院方单点登录、跨域嵌入或浏览器通信。
