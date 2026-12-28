# 第三轮 04　调岗与撤权后的数据权限

[返回第三轮总览](research-validation.md) · [H-07 业务数据范围](research-analysis.md#h-07-业务数据范围) · [网关调用对照](research-permissions-workspace.md#第二轮调用核对)

**核心判断**　用户从甲科调到乙科，即使仍能调用同一个绩效接口，也不能据此判断他还能看甲科数据。只调整网关接口授权，既无法解决同一接口的数据范围变化，也管不到从聊天、历史报告或工作区再次拿到的旧内容。

例子中，周五生成了甲科医生绩效，下周一调岗。应把周一的动作分成三类，分别由业务方确认。

| 周一用户想做什么 | 建议采用的规则 | 需要权威业务方明确的事项 |
|---|---|---|
| 重新查上周明细、刷新图表、自动生成下一期报告 | 每次按当前身份向业务服务核实可查的机构、时间及字段，再执行固定 SQL。取不到范围则停止 | 过去任职期间的记录是否仍获准查询，兼岗和代理如何处理 |
| 打开本人上周已经收到的原回答或报告 | 单独确定历史留存和访问政策。敏感内容默认先核实再展示，允许保留时可只显示标注日期的旧副本 | 是否有独立的留存义务，哪些人可查看、下载、转发，保留多久 |
| 让模型沿用旧结果分析、用脚本合并旧文件、给新一期导出 | 属于新的使用动作，须核实输入来源及本次用途。无权的输入不能进入模型、脚本或导出文件 | 是否允许某类旧副本参与二次处理，受哪些来源限制 |

“保留记录”与“继续向本人展示”也分开处理。历史可依法保留用于审计，即使本人已无权打开。已经交付到个人设备的普通文件，服务器无法保证撤回。此处是建议的产品规则，项目没有代替业务方决定追溯权限。

## 一手资料与可借鉴的边界

- [NIST SP 800-162](https://csrc.nist.gov/pubs/sp/800/162/upd2/final)描述了按主体、资源、操作和环境进行授权。可用它区分“本人查看历史”和“用旧材料生成新报告”。本项目仍由各业务服务解释科室、岗位、历史范围，无需新建一套医院授权系统。
- [Microsoft Power BI 导出](https://learn.microsoft.com/en-us/power-bi/visuals/power-bi-visualization-export-data)区分导出时的数据范围、允许的导出类型和受保护文件上的权限。数据助手现有普通 CSV 或 HTML 附件没有这种离线保护能力。
- [Amazon S3 预签名链接](https://docs.aws.amazon.com/AmazonS3/latest/userguide/using-presigned-url.html)属于持有链接即可尝试访问的凭据，受签发凭据、存储策略、失效时间等约束。[RFC 9111 的 no-store](https://www.rfc-editor.org/rfc/rfc9111.html#section-5.2.2.5)约束缓存，无法保证文件没有被另存。下文只按项目代码分析对象存储路径，未实测部署中的 MinIO。

## 当前证据

### 新取数与定时执行

- [角色授权并集](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L80)允许多个角色和普通技能提供同一接口资格。网关会[复核本次调用](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L178)。撤掉某个角色之后，其他来源仍可能有效。业务服务还需要在患者、机构、日期、字段等范围内裁决。现有[医生演示 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L4)不能证明已实现真实院内调岗后的行级隔离。
- 撤掉最后一项定时功能授权时，[数据库函数](../../deploy/migrations/V54__scheduled_owner_user_id.sql#L58)暂停计划、撤销未结束期次的凭据，排队和待确认期次转为取消。执行中的期次标记为已撤权并令凭据过期。授权在其他角色上仍然存在时不会进入此处理。失去某个科室的数据范围与失去定时功能是两个事件，前者不自动触发这个暂停条件。
- [后台执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L205)优先回到本人原会话，[网关后台身份](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L6)以有效账号、当前领取和会话等核实。即使新查询会被拒绝，模型也可能从旧聊天得到内容。数据型计划应要求本期有授权范围内的取数证据，禁止把上期答案作为本期取数成功的依据。纯提醒不应因此被要求调用业务接口。

### 页面、模型与个人记忆

- [聊天历史页面](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L166)先查会话归属，再从[原生日志](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L74)投影事件，未按每条旧回答追溯原业务权限。页面中的文本摘录和点击引用下载原件是两条读取路径。
- [可见原文回读](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L103)按本人、当前或跨聊天范围、私密与撤回标志和清除时间判断。关闭记忆后仍提供[本聊天回查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L75)。[上轮组件验证](research-permissions-workspace.md#L162)已区分上述情形。本轮不重复测试。还需覆盖同聊天自然续聊时已经装入的模型上下文，不能只限制主动搜索。
- [自动学习](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L94)按本人、记忆设置和会话检查，设计上只整理用户发言。用户自己粘贴的旧数据仍可能出现在发言中。[失去记忆功能](../../deploy/migrations/V52__personal_memory.sql#L117)会停止学习、清理处理进度，此处没有按原业务范围重算已存偏好或摘要。[个人技能依赖检查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L167)校验已声明的接口能否使用，不能推断写在步骤中的历史示例仍获准使用。建议保留通用偏好、话术和去除数据的操作步骤，对带业务内容的摘要、原话和示例单独判定。

### 转存结果和沙箱快照

- [运行时](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L310)在共享结果开启时按 `IsolationScope.USER` 装配存储和 `read_file`。[读取器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java#L41)检查当前身份、结果目录、路径和页界，然后从共享存储读取，没有在此查询原业务接口或科室权限。模型若已有结果路径，同一用户跨会话可以续读。即便只限制了跨聊天搜索，已知路径的读取仍是独立行为。
- [平台用户标识](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcUserAccountPort.java#L37)为登录名，经[运行请求](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L912)传入[原生上下文](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L348)。这与会话归属和快照使用稳定账号主键不同。若部署允许更名或复用旧登录名，应单独测试结果命名空间，不能仅凭同名匹配认定是原账号。本轮没有创建、删除或复用真实账号，也未证明当前用户管理入口支持同名重建。
- [运行技能脚本](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L85)会先检查当前技能附件。[快照绑定与恢复](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SandboxSnapshots.java#L58)另按类型、账号主键、聊天、定时期次决定工作区，读写时复核活跃轮次与停止信号，定时执行还查[期次有效性](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/skill/SandboxSnapshotsMapper.xml#L4)。工作区标识没有技能编码和文件内数据的原始业务范围。同一聊天中的其他已授权脚本可能复用之前留下的文件。按目录或容器隔离无法单独判断旧工作文件能否在调岗后恢复。

### 报告、医生导出与知识原件

| 入口 | 当前检查及依据 | 调岗或撤权后需要明确什么 |
|---|---|---|
| 计划管理页与旧报告 | [管理页](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L81)要定时功能及对应管理接口。[报告下载入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/AgentController.java#L83)经[聊天服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L200)和[报告读取](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L87)，用[有效登录账号主键](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L31)查[本人成功期次的文件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L286)。该下载查询未附加当前计划功能或原科室授权 | 仅停止定时能力，可按政策保留本人的已交付历史。若原业务范围也丢失，敏感附件与聊天正文应同时核实。不能只隐藏管理页入口 |
| 医生导出 | [导出上传](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorExportUploadApi.java#L88)接受参数中的文件内容及会话号，按内容摘要和文件名存放，向[存储签发端](../../common/object-storage/src/main/java/com/djzy/assistant/common/storage/s3/S3ObjectStorage.java#L201)请求 30 分钟下载地址，支持无地址返回。[文件登记](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcArtifactRegistryMapper.xml#L5)未直接记录账号主键及原始查询权限，设置 7 天到期时间 | 导出接口已获授权，仍不足以证明提交的文件内容全部可导出。签发后的对象地址不经过平台逐次鉴权，不可承诺平台撤权立即使已发链接失效。到期字段也不能证明对象已经物理清除 |
| 聊天引用中的知识原件 | [元数据和下载](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeSourceController.java#L26)均检查当前用户、[库访问资格](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeSourceAccess.java#L36)、删除状态和待发布状态。[知识库查询](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L5)按账号状态、角色和库开关计算；新检索还看能力与当前版本 | 原件按当前库权限，已获权时可核对历史版本。旧答案中的摘录仍受历史政策约束。撤销检索接口、关闭某个检索能力、撤掉库授权的影响各不相同 |
| 管理端下载原件 | [管理下载](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeDocumentController.java#L97)要求管理员角色，[文件服务](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDocumentService.java#L122)检查库与删除状态。该入口没有调用普通用户的库权限判断 | 确认运维管理员是否应有原文读取权，需分离时增加独立内容管理权限，不从配置管理员身份推断可读所有资料 |

## 本机隔离核对

在提交 `c10dac5` 上，以 JDK 21.0.2 通过标准输入执行 JShell。用内存编译比较 `ScheduledTasks`、`ScheduledReports`、`KnowledgeSourceController`、`DoctorExportUploadApi`、`SharedResultReader`、`SandboxSnapshots` 六个顶层类，字节分别与运行时加载的本机构建文件一致。替身只提供合成身份、授权结果、元数据或内存字节，无实际网络、业务数据库、容器和模型调用。

| 实际调用 | 条件和观察 | 能证明到哪里 |
|---|---|---|
| 4 次 `ScheduledReports.download`，经实际 `ScheduledTasks.artifactName` | 模拟甲有一份已成功报告，先后核对其计划功能开启、关闭，再下载同一编号，两次得到相同字节。换乙得到 404，模拟查不到活跃账号得到 403。对象存储替身只收到前两次读取 | 下载方法未额外检查计划功能。账号和文件归属由 Mapper 替身提供，实际 SQL 未运行。403 为服务内部异常，停用账号在正常登录入口可能更早被拒 |
| 5 次 `KnowledgeSourceController.download` | 模拟有库权的在用版本与历史版本均返回 200，读出 3 字节。无库权、待发布版本均抛禁止访问异常，已删除版本抛来源不可用。五次均查询库访问，只有两次读取文件 | 验证了该控制器对当前资格和状态的处理。未调用知识服务、签名链或真实存储 |
| 2 次 `DoctorExportUploadApi.upload` | 用两个模拟调用人、同一文件名与内容并传同一合成会话参数，得到不同文件登记号、同一对象键。两次均请求 30 分钟预签名，登记均收到输入会话参数 | 验证上传方法与登记参数。没有运行网关、切面或真正签发链接，不能据此判定有人能获取他人的文件 |
| 3 次 `SharedResultReader.readFile` | 使用 AgentScope 2.1.0-beta2 的 `RemoteFilesystem` 和 `InMemoryStore`，按用户隔离。甲在两段聊天用相同路径均读到原结果，乙用同一路径读取失败。未使用本地文件系统读取 | 验证同一运行用户的跨聊天读取。没有模拟调岗通知、账号同名重建或真实 PostgreSQL |
| 7 次快照标识计算 | 反射调用当前 `SandboxSnapshots.key`，相同输入结果相同，分别变更类型、账号、会话和两个定时期次，得到 6 个不同标识 | 验证输入维度，未还原归档、运行其他技能或验证在途撤权 |

## 建议的统一方案

**推荐将“是否还能使用这份结果”作为各业务服务能回答的问题。** 例如用户仍有绩效查询接口，旧报表含甲、乙两科，当前只准看乙科。业务服务若无法确认整份报表仍可使用，就不把原表送给模型。若可以重新查乙科，单独计算、明确标注新口径，保留原记录的日期与状态。不从合计倒推出甲科数值，不把原表删掉几行后沿用旧总数。

1. **业务服务决定范围。** 复用网关识别的账号和接口资格。业务服务按账号主键关联人员与有效岗位，执行固定 MyBatis 查询时检查组织、时间、字段和操作。返回结果时随附服务可复核的来源编号。来源在业务侧记录当时的实际范围、数据时点、敏感级别和允许的用途，禁止模型自填。角色变化信号可以促使重新核对，不能替代院内岗位变化的权威判断。
2. **平台记录来源关系。** 在平台自管表按账号主键、资源类型和资源编号登记来源。例如消息编号、记忆条目、转存键、报告编号、沙箱版本。优先复用已有请求编号、会话和期次关系，保持 AgentScope 原生表不变。统计结果、摘要或报告混合多处来源时，继承参与本次生成的全部受限来源；任一来源不能核实时整份暂停使用，能准确拆分时才交付独立部分。输入缺少可信来源的上传文件或自由文本按业务明确的分类处理，禁止由模型自行宣称已脱敏。
3. **读取前按动作判断。** 通过现有服务间签名请求批量核对当前账号、来源集合和本次动作。查看历史、输入模型、脚本处理、下载与再次导出分别判断。展示端同时处理标题、文件名、预览、消息、引用和下载。模型侧覆盖原聊天上下文、搜索原文、记忆摘要、转存续读、工具结果和确认续跑。无法安全过滤旧上下文时，阻止带原状态续跑，提供干净的新会话继续处理。
4. **文件和快照分别收口。** 受限文件走登录后的平台读取入口，核实归属及用途后再取对象。临时链接仍有有效窗口，要求立即失效的业务不发直链。以独立文件登记号核对权利，不按共享对象键撤销其他人合法的登记。对整包快照优先按版本记录其全部来源，范围变化且无法核定时启动空工作区，保留旧归档供治理。无需逐文件剖析或调整原生过期机制。
5. **执行与交付分开复核。** 对长查询、定时任务和在途模型调用，在读取前、将数据发给模型或下游前、交付前复核相关来源。已发送到外部的内容无法追回。撤权后阻止新的读取、续传和交付，已发出的写操作按原回执核实，不能因没有权限重查而重复提交。审计记录当时账号、动作、来源、判定时间、实际范围依据和原因，避免复制明细、下载链接与凭据。

统一路径覆盖多业务域、交叉汇总及后台交付，成本是业务服务需提供来源复核能力，平台各读取点也需接入。可在同一请求内合并同源判定，验收批量回查额外延迟。不要依赖长期缓存、固定等待令牌过期或只监听角色表变动。

## 改动较小的方案

先选一个有权威人员关系、可确认权限变动的业务域。该域的新查询、分页、下钻、刷新和导出统一复核。对未具备持续复核能力的敏感结果，先限制功能范围。

- 只在本次获授权的请求中提供核准结果。若平台会自动留存完整正文或工具输出且无法隔离，则仅返回可公开的概览和登录后重查入口，原始明细留在业务服务。不能做到时暂缓该域敏感明细接入。
- 未能核实旧材料时，不将旧会话、摘要、大结果、工作区或成功附件用作新取数依据。敏感报告仅通知“结果已生成”，用户打开时再查。已交付历史副本按明确政策处理，不能通过按钮隐藏代替服务端控制。
- 沿用普通知识库的当前库权限检查，复用计划撤权函数和既有网关判定。没有受限数据的日常提醒、通用偏好与个人操作步骤继续按原规则使用。

这条路径改造较少，代价是暂时不能跨轮复用敏感明细、恢复相关沙箱或无条件下载旧报告。若目标是跨多轮分析、跨业务域汇总及交付可追溯的历史报告，建议采用统一方案，先把一个业务域从查询到再使用完整验收，再扩展。

## 验收与待定

| 用例 | 应核实的结果 |
|---|---|
| 医生调岗但接口权限未变、兼岗少一科、历史任职期仍获授权 | 使用权威关系判定每种情况。无权限不能算业务数为零，变更前后同一页签、旧游标及合计不能混用 |
| 只撤技能绑定，其他授权仍在；再撤最后一个接口来源 | 直调与指定技能分别符合网关结果。旧报告能否看、能否送入模型按另行确认的政策判断 |
| 只撤定时功能、只撤某个业务域、两者均撤、随后重新授予 | 覆盖排队、运行、待确认、成功四种期次。未授权任务不继续，已作废凭证不得复活。新一期不得借用上期数据冒充最新结果 |
| 原聊天继续、新聊天主动回查、记忆整理、大结果第二页、另一技能恢复工作区 | 对每个入口记录模型和脚本实际收到的输入，确保没有先送出再在界面遮挡。检查换号、同名重建和原文撤回 |
| 同一来源有历史版、待发布版、已删除版，随后撤库权 | 预览和原件均复核。普通用户下载、管理入口、聊天旧摘录分别按对应授权验证 |
| 旧报告链接、已签发对象地址、已下载文件、合并两科的导出文件 | 验证平台可控制的再次下载及混合来源限制，量出已签链接剩余有效窗口，明确外部副本不可追回的边界 |
| 取数后交付前变更岗位，或业务授权服务不可用 | 阻止新增敏感使用，告知“暂无权限”或“暂时无法核实”。已发生的写入单独核实，避免重复执行 |

**需要业务方先定的三件事**　谁提供带有效期的人员与科室关系，历史记录按任职时还是当前可见范围判断，哪些旧副本可以留存、展示、复用或导出。后续还要确定撤权时效与在途交付策略。当前没有真实人员关系和院方留存政策，本轮无法认定真实院内隔离、线上撤权时延或离线文件保护已通过验收。
