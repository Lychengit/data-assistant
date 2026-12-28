# 权限从哪里来，发布后谁能用，模型看到了什么

[第九轮总览](research-decisions.md) · [上轮角色和接口拆分](research-access-options.md) · [个人技能复制](research-skill-portability.md) · [模型适配器对照](research-model-options.md)

**建议先改进发布前的影响说明。** 本轮在查看发布预览后，另一位管理员换了获准使用技能的角色。草稿修订号、技能状态修订号都没变，原预览仍能完成发布。新增的接口给了后来的角色。管理员想确认“给了谁”，需要看到当下的授权来源。

以下按 11、12、19、20 分开讨论。每个对照都用合成数据，不代表实际账号发生过这些变化。改法尚未实施。

## 权限诊断 · 为什么撤掉一个授权仍能调用

[网关读取当前目录](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L39)时，公共授权服务返回接口集合、每个技能绑定的接口集合以及功能权限。角色直配和角色经技能获得的接口被[合并去重](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L81)。因此这个结果适合判断资格，只靠它回答“哪条授权还在生效”会缺信息。

**逐步撤回对照。** 给同一测试账号两个角色 A、B，普通技能 S 只绑定 `doctor.performance`。各步用[现有授权方法](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L96)重新判断。另按当前角色逐条数出这组有效配置中的授权来源。

| 累积操作 | 有效来源 | 本次授权结果的三个集合与第一步完全相同 | 指定 S | 不带技能编码 |
|---|---:|---|---|---|
| 只经 A 获得 S | 1 | 是 | 允许 | 允许 |
| B 也授予 S | 2 | 是 | 允许 | 允许 |
| B 再直配绩效接口 | 3 | 是 | 允许 | 允许 |
| 撤去 A 的技能授权 | 2 | 是 | 允许 | 允许 |
| 撤去 B 的技能授权 | 1 | 否 | 拒绝 | 允许 |
| 撤去 B 的直配 | 0 | 否 | 拒绝 | 拒绝 |

第一步与第四步授权来源已经完全不同。第五步有接口调用资格，原来的技能路径已经失效。诊断页若只显示“用户可调用”，管理员仍无法解释这名用户为什么不能用指定技能。这里对照的是当前普通接口的授权判定，未验证业务数据范围或历史操作。

### 一次查询有没有必要逐个技能读绑定

[仓储](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcPermissionRepository.java#L28)分别读取角色、直配、功能权限和可用技能，随后每个技能各查一次可用绑定。[查看一个技能的依赖](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L110)也会先取得整份授权。用 JDBC 包装器统计这一次 `interfaceGrants` 的 `prepareStatement` 次数，不含角色登录、元数据、其他控制器查询或下游请求。

两个角色同时授权相同的 N 个普通技能，一半有生效绑定，四分之一未批准，四分之一没有绑定，另有一项角色直配。候选方案只把最后 N 次读取替换成一条内存 MyBatis 查询，沿用[有效性条件](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L19)，按可见编码集合绑定 `IN` 参数，返回技能编码和接口 ID。先为每个可见技能建立空集合，再合并结果，免得丢掉纯步骤技能。无技能时跳过此查询。

| 输入 | 可见技能数 | 其中空绑定数 | 原查询次数 | 候选批量查询次数 |
|---|---:|---:|---:|---:|
| 无技能，仅直配 | 0 | 0 | 4 | 4 |
| 重叠授予 8 个 | 8 | 4 | 12 | 5 |
| 重叠授予 128 个 | 128 | 64 | 132 | 5 |
| 重叠授予 256 个 | 256 | 128 | 260 | 5 |
| 停用共同依赖的接口 | 256 | 256 | 260 | 5 |
| 恢复接口，停用 32 个技能 | 224 | 128 | 228 | 5 |

另测 1 个、32 个、增加一项内置功能但未放入其发布记录、部分角色授权设为不可见。十组的接口、技能映射与功能权限均完全相同。原方法对同一普通技能只查触发资格和当前绑定，在有权的样本中为 4 次。这个局部对照不含完整详情入口的其他步骤。加速授权并集也不会自动恢复已合并的授权来源。

**统一方案。** 保持公共授权服务负责判断。其仓储批量返回带技能编码的绑定。管理诊断按账号和目标接口另取必要的角色直配、角色技能、功能权限来源，沿用同一有效性规则，分别输出实际生效与仅配置。目标若是内置功能，还需核对[专属接口和后台身份](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L192)。不把角色明细下发模型。涉及几次读取时，需明确显示计算时点，要求稳定快照则在业务库做短时一致读取。不能把本次来源当作上次请求的授权记录。

**小改与建议。** 若先做管理排查，按目标接口展示现有角色直配和技能绑定，不计算全平台人数。先用上表六步验收，要求准确指出每次还剩哪条路径。若当前技能量小，不急于优化。若授权查询已限制吞吐，优先对照批量读取，补验目标库参数规模、查询计划、并发撤权和耗时。十组只是静态结果等价，不能据此宣称线上快了多少。

## 技能发布 · 草稿没动，为什么实际影响用户换了

[管理页准备预览](../../web/src/views/admin/SkillDraftEditor.vue#L153)先保存草稿，再读技能状态。弹窗[显示当前角色](../../web/src/views/admin/SkillDraftEditor.vue#L275)，确认时只提交技能编码和草稿修订号。[发布事务](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L80)复核草稿、技能状态和接口，再替换绑定。[角色可见性变化](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcRoleSkillAdminRepositoryMapper.xml#L31)只写角色授权，不推进技能的生命周期修订。

**两名管理员交替操作。** 两个测试账号各只有自己的角色。初版技能仅查绩效，修订 2 新增医生列表。以下为实际管理方法依次提交的结果，每步都重新查询资格。

| 操作 | 草稿修订 | 生命周期修订 | 技能可见角色 | 甲能调用 | 乙能调用 |
|---|---:|---:|---|---|---|
| 管理员一查看待发布草稿和当前授权 | 2 | 1 | 甲 | 绩效 | 无 |
| 管理员二授予乙并将甲设为不可见 | 2 | 1 | 乙 | 无 | 绩效 |
| 管理员一按原预览发布 | 2 | 2 | 乙 | 无 | 绩效、列表 |
| 管理员一看过归档详情后，管理员二恢复甲的可见性 | 2 | 2 | 甲、乙 | 绩效、列表 | 绩效、列表 |
| 按先前看到的生命周期修订 2 归档 | 2 | 3 | 原角色绑定仍在 | 无 | 无 |

再提交相同修订的发布请求，返回修订 2，未新增发布审计，技能仍为归档。原因是[已发布修订直接返回](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L71)早于状态检查。只有另行恢复并启用，两个账号才重新得到接口。这次重复提交直接调用管理方法，未模拟归档页面展示发布按钮。返回发布记录说明该修订曾经发布，不能证明当前已启用。

**统一方案。** 若管理员需要确认受影响的角色，预览应列出操作对象、预期生效状态、角色和绑定变化。确认时在现有发布或[归档事务](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillLifecycle.java#L48)复核要确认的配置。角色授予、撤销等路径须采用一致的串行化规则。现有[授权锁技能行，但撤销只查询编号](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcRoleSkillAdminRepositoryMapper.xml#L25)，单在发布时锁技能不能保证角色集合稳定。变化则返回最新差异供管理员重看。若还要保证具体人员名单，另需覆盖角色成员变动及其他授权来源，不能只比较角色编码。

**小改与建议。** 目前先在弹窗写明“按查看时的角色估算，发布时按实际授权生效”，提交后重读实际状态与角色。已发布、当前启用、当前对哪些角色可用分开展示。无论选哪条，都不要让重复发布自动启用归档技能。若将来加入高影响写接口并要求所见角色与生效角色严格相同，再选事务复核。验收重放表中交错，另做角色不变但成员变动、只撤销、重复提交和草稿被改四组。

## 团队共享 · 已复制的个人技能能查到，还能不能执行

设想用户已经把同事的月报流程另存为自己的个人技能。这里从个人条目已存在开始，未模拟团队分享入口。技能依赖 `doctor.list`。在[个人目录](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L123)中，按本人和启用状态选取候选。搜索也按本人列出启用记录。[读取详情](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L158)时才对声明的依赖做[当前授权检查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L168)。

**同一份个人技能，六个状态。** 两种入口分别使用普通聊天和有效的定时执行凭据替身。每一步都重新装配工具并通过本轮调用器调用个人搜索、技能详情。定时账号保留计划功能权限。两种入口的结果一致。

| 累积操作 | 提示中有技能 | 搜索时能找到 | 取步骤 |
|---|---|---|---|
| 依靠平台技能获得医生列表 | 有 | 能 | 成功 |
| 撤销唯一提供该接口的角色技能授权 | 有 | 能 | 拒绝 |
| 恢复授权，未修改个人技能 | 有 | 能 | 成功 |
| 单独停用医生列表，绩效仍可用 | 有 | 能 | 拒绝 |
| 重新启用列表 | 有 | 能 | 成功 |
| 关闭个人技能功能，业务资格仍在 | 无 | 无个人搜索工具 | 本次空初始目录下不注册技能详情 |

此组从开始就关闭了记忆加载，初始工具目录为空。若用户另有平台技能，基础工具可继续存在。[本轮装配](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L84)和[调用时重新核对](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L120)各有作用。被拒两组均得到 `PERSONAL_UNAVAILABLE`。目录出现只能说明有一份启用中的个人方法。接口停用与本人失权都可能令步骤暂不可用，权限恢复后不用重新导入。

**统一方案。** 团队维护同一份流程时，源记录由团队管理。成员查详情时分别检查当前成员关系、该流程是否仍发布、本人能否使用所列业务接口。团队权限只控制看步骤，调用仍由网关和业务服务判断。若允许另存脱敏副本，界面应明示副本会独立保留，分享者撤回原件无法自动收回已另存的文字。共同维护和可独立保留按用途选一种，避免给用户互相冲突的承诺。

**小改与建议。** 如果目标只是教同事做同样的统计，先沿用[个人技能保存检查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L134)和按需读详情。可在个人管理页提供“检查当前依赖”，列出本人可处理的原因。用户点名失效技能时明确提示步骤暂不可用，不能悄悄替换。无需在每轮把全部个人技能逐条送去查授权。验收增加另一角色补回同一接口、缺一项依赖、定时凭据失效和移出团队。现阶段未验证成员管理或跨账号复制，也没有执行实际业务调用。

## 按任务选模型 · 个人技能加载量和真正执行的模型能否对上

**当前有两个独立的选择时点。** [聊天和定时任务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L892)先装配个人信息。启用个人技能或跨会话记忆时，[个人提示预算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L190)读取生效模型的窗口。随后 [AgentScope 运行时](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L224)调用 [prepare](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L118)再次读取生效配置，决定共享实例和要构造的模型。若两次之间切换配置，先放进提示的内容量仍按第一次计算。

使用 30 条合成个人技能候选，每条摘要为 150 个英文字母，初始工具清单为空，无历史长度和偏好。按当前方法生成提示后，指定模型配置替身下一次提供哪一份配置。用真实 SDK 创建模型，只读取窗口元数据，不发送推理请求。

| 装配时测试名称 | 运行时准备的名称 | 首次放入的技能数 | 个人提示字符数 |
|---|---|---:|---:|
| deepseek-flash | deepseek-flash | 30 | 6,844 |
| deepseek-flash | gpt-5 | 30 | 6,844 |
| gpt-5 | deepseek-flash | 2 | 811 |
| gpt-5 | gpt-5 | 2 | 811 |

首列涉及的两个 SDK 返回值分别是 1,000,000 和 0。[项目预算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L73)遇到非正值采用 8,192。该 SDK 还把 `gpt-4o` 识别为 128,000，`gpt-4.1` 为 1,047,576，`glm-4.5` 为 0。模型名仅用于复现实例构造。0 表示此处没有获得正的窗口值，不能据此推断供应商真实容量。提示字符数也不能直接换算收费 Token。[没有放入首批时](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L221)仍有主动搜索提示。

**另外两项容易误读的行为。**

- [项目启用原生压缩](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L276)。核对 [AgentScope Java 2.1.0-beta2](../../pom.xml#L34) 的 [harness 发布包](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.1.0-beta2/)。同配置的 `CompactionConfig` 实例返回预留 20,000、显式触发阈值 0。用 `javap -p -c` 核对 `CompactionMiddleware.onReasoning` 和 `windowOf`，有效窗口可以包含已学习值，仍取不到正值时传给压缩准备逻辑的阈值是 160,000。个人技能预算使用的 8,192 与压缩阈值服务于不同步骤。没有实测某轮在何时真的触发压缩。
- [新建共享实例的日志](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L332)又调用 [modelKeyFor](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L112)。在内存中依次调用这几个方法，先准备 A，再切换 B，然后用已准备的工厂构造。造出的仍是 A，重读的键却为 B。若第二次改成没有生效配置，工厂仍可构造 A，重读键会抛 `NoModelConfiguredException`。这说明独立重读不适合证明本次所用模型，未模拟完整共享实例初始化或线上异常。

**统一方案。** 沿用现有 [ModelProvider.Prepared](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/ModelProvider.java#L19) 的思路。服务端按可信用途一次确定模型配置修订、模型键及可用窗口。个人提示装配、运行时选共享实例和记录日志使用同一选择。模型客户端与构造工厂只在受信的进程内使用，凭据不放进请求属性、持久化记录或模型提示。聊天和定时任务用各自启动时的当前选择。等待确认后重启一轮时重算并标明实际使用的修订。后台[记忆整理](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L124)已有用实际模型对象获取窗口的范例。

**小改与建议。** 当前先保留单一生效配置。让装配日志使用已经准备好的键。个人上下文估算同时返回所用的非敏感模型标识，运行时若发现配置已变，在首次推理前重新核算提示。若配置持续变化，限制重算次数并给出重试提示，不能重复领取定时任务或重做已执行步骤。计划做多个用途的模型路由时，直接选统一方案，更容易保证提示和客户端一致。验收除四组对照外，覆盖共享实例命中、配置停用、后台周期执行、切换节点恢复和未加载技能的主动查回。确认能记录真实选择后再投入模型效果测试。

## 复核范围

以 `c10dac5` 为基线。JDK 21、MyBatis 3.5.17、H2 2.3.232 PostgreSQL 模式，加载[管理端测试表结构](../../management-service/src/test/resources/schema-h2.sql#L26)。查询次数组直接构造配置行。发布、角色授权、归档、恢复通过项目服务和仓储执行，按事务提交。审计写入器只收集事件。不同管理员的变更按顺序人为交错，未测并发争锁。个人记录和模型配置读取用 Mockito 替身，授权和注册状态通过实际仓储查询，未运行真实定时调度。个人搜索由替身返回已匹配的记录，没有实测 PostgreSQL 名称匹配和排序。

内存重编译所用授权、技能、个人上下文和模型提供者等 15 个顶层类，生成的 51 个类文件与加载版本逐字节一致，另核对 7 份 Mapper XML 与源文件一致。试验未接项目数据库、外部模型或业务服务，没有消费推理额度。以上试验没有改变当前授权、发布、记忆或模型配置。
