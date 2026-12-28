# 授权、发布与技能使用的四个反例

[第十轮总览](research-counterexamples.md) · [第九轮对照](research-authorization-decisions.md)

**最值得先讨论的是发布预览到底承诺了什么。** 同一个技能，预览前后连被授权角色的成员都没有变，只调整另一个角色的成员，就能改变这次发布后首次拿到接口权限的人。若管理员只想知道哪些角色能用技能，当前信息有价值。若要知道哪些人会因此首次获得接口资格，就得检查他们的其他授权来源。

## 普通接口的授权来源

**议题 11。** 管理员问“为什么撤掉 A 还能查医生列表”，需要先问清调用有没有指定 A。[授权判断](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L96)在指定技能时会核对该技能能否触发、是否批准绑定接口。省略技能时检查[合并后的接口集合](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L81)。同一个账号可能已经失去经 A 调用的资格，仍能直接查列表。

本轮在内存中构造了一条管理端候选查询，按目标用户和 `doctor.list` 列出所有有效来源。它沿用现有的[直配条件](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L40)、[可见技能条件](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L29)和[绑定条件](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L19)。两个分支用 `UNION ALL` 合并，返回角色、授权方式和相应的技能编码。技能分支仅用 `EXISTS` 检查是否发布过。

给一个启用账号四个角色，其中两个分别授予技能 A，一个授予 B，一个直配接口。A 有两次发布记录。独立切换接口启用、两个 A 角色各自可见、A 启用、A 绑定列表获批、B 角色可见、是否直配，共 128 种组合。每次同时调用现有 `decideApiCall`。

| 调用方式 | 从候选查询推导的条件 | 与现有判定相符 |
|---|---|---:|
| 省略技能 | 至少一条有效来源 | 128 / 128 |
| 指定 A | 至少一个角色经 A 授予该接口 | 128 / 128 |
| 指定 B | 至少一个角色经 B 授予该接口 | 128 / 128 |

其中 **39 组能直调却不能指定 A**。有 0、1、2、3、4 条来源的组合分别为 77、28、18、4、1 组。所有条件开启时，若直接关联每次发布的记录，会得到 6 行。正确答案是 4 条来源。A 的两次发布会让两个角色都重复一次，若只按技能编码去重，又会丢掉其中一个角色。

- **统一方案。** 公共授权模块复用相同的有效条件，为管理员提供按账号和接口展开来源的只读查询。执行继续由原授权服务裁决。普通用户只看自己的可用性，不下发角色明细。验收时分别核对资格、来源个数和来源身份，避免仅凭真假相同就认定解释正确。
- **小改。** 只显示“可直调”“能否经所选技能调用”两项现成判断，不推断哪个角色授予。适合只解释为何这次被拒。
- **建议。** 如要支持发布影响分析，复用统一方案。这里仅验证普通角色和普通技能。内置功能单独核对，数据范围和服务可达性仍要看实际调用。当前来源不能证明历史某次调用当时的状态。

## 预览相同但首次获权的人不同

**议题 12。** [编辑器](../../web/src/views/admin/SkillDraftEditor.vue#L153)可读取[技能影响信息](../../management-service/src/main/resources/com/djzy/assistant/management/service/SkillLifecycleMapper.xml#L5)。上轮交换能用技能的角色，本轮保留角色名称，改变角色成员，并观察[发布](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L80)和[归档](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillLifecycle.java#L48)后的实际授权。

月报技能 A 原来只有绩效接口，草稿新增医生列表。角色 `report` 可以用 A。另一角色 `other` 通过日报技能 B 获得列表，还有用户通过角色直配获得列表。下表是六个合成账号，编号省去前缀 u。每一步读取的 A 详情对象都与初始对象完全相等，草稿修订号 2、生命周期修订号 1，发布前均无人能经 A 查询列表。

| 发布前操作，按顺序累积 | 能用 A | 已能直调列表 | 若此时发布，首次能查列表 |
|---|---|---|---|
| 初始预览 | 10、11、12 | 11、12、13、14 | 10 |
| report 中 10 换成 13 | 11、12、13 | 11、12、13、14 | 无 |
| report 中 13 换成 15 | 11、12、15 | 11、12、13、14 | 15 |
| 仅在 other 中把 11 换成 15 | 11、12、15 | 12、13、14、15 | 11 |

**最后两行连 A 的成员名单、原先能查列表的人数及预计新增人数都一样。** 用户 15 后来经 B 获权，用户 11 同时失去 B。此时真正发布，11、12、15 都多了经 A 查询的路径，其中仅 11 首次能查列表。发布后直调名单为 11、12、13、14、15。再归档 A，三人都失去经 A 调用的路径，仍能直调的是 12、13、14、15。

- **统一方案。** 管理端把“谁能用技能”“谁多了一条路径”“谁首次获得接口资格”分开。对新增的每个普通接口，以发布后能经该技能调用的用户集合减去变更前已有该接口有效资格的用户集合。移除时对照变更后还保有哪些来源。按稳定用户 ID 去重，分角色汇总允许重叠。现有角色查询可复用，涉及其他角色的资格用集合查询计算，避免按账号循环请求网关。
- **小改。** 页面只承诺展示当前关联角色及接口变化，注明查看时点和“成员及其他授权变化会影响实际结果”。在提交前刷新一次，刷新后仍可能变化。
- **建议。** 先把预览承诺说明白。需要影响名单时再做统一查询，给出计算时点。若要求管理员只批准看过的那批人，单靠草稿修订号或比较总人数都不够。还须定义在提交时如何复核集合及处理并发变更。即使发布时一致，未来角色成员仍会变。本轮验证了上述顺序变化，未验证并发事务、大规模名单的成本或前端操作。

## 读过步骤能说明采用了吗

**议题 19。** 当前聊天在[结束运行后](../../web/src/views/ChatView.vue#L89)可以显示[“上次采用”](../../web/src/views/ChatView.vue#L730)。决定这条记录的时刻在 [`skill_details` 读取个人技能](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L158)时。校验技能及接口依赖通过，就会[写入该轮次的技能编码](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L38)。此时模型刚拿到步骤，尚不清楚是否会照做。

通过真实的 [`PersonalContext.prepare`](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L56) 和工具调用入口读取两项无接口依赖的合成个人技能，经[状态接口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalController.java#L24)检查结果。全程没有调用业务工具。

| 操作 | 状态中的技能 |
|---|---|
| 开始第一轮，先后查 A、B 的详情 | 空 → A → B |
| [第一轮按失败结束](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L233) | B |
| 将 B 改名并把修订号改到 2 | 编码仍为 B，名称显示新名称 |
| 开始第二轮，第一轮又尝试读取 A | 新轮为空，旧轮被拒，仍为空 |
| 第二轮查看 B，模拟确认后续接 | 续接仍显示 B |
| 续接中查看 A，按成功结束 | A |

两个对照会话分别属于同用户的另一聊天和另一用户的同名聊天，保留原值。两轮成功标志分别为假、真。[状态组装](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L72)会按编码查当前条目。由此可以解释为什么点开旧提示可能看到今天才修改的名字。

- **统一方案。** 若团队共享要统计效果，将查看详情、执行过相关操作、结果是否满足要求分别记录和展示。技能可以只包含写作步骤，也可以与其他技能使用同一接口。仅凭读取、同轮工具调用或轮次成功均不能认定采用。需要可信的“按此技能完成”时，应有可核验的任务结果或用户反馈。团队统计不暴露个人步骤和对话。
- **小改，优先推荐。** 文案改为“上一轮最后查看的个人技能”，按钮写“查看当前步骤”。保留现有隔离与模型自主选择，不要求存历史版本、给计划绑定技能或强迫执行。验收至少覆盖只查看、先后查看两个、失败、改名、旧轮迟到和不同用户同名聊天。这里验证的是个人技能，未假定团队共享已上线。

## 同一模型也可能看不到点名技能

**议题 20。** 即使固定模型配置，增加对话长度也能让点名技能从初始提示中消失。原因在[上下文预算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L190)和[候选装入方式](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L221)。程序按顺序放入完整的名称、摘要、编码。第一条超出剩余空间就提示使用 `personal_search` 并返回。**候选仍可主动查回**，本轮未测模型会不会主动查。

用[项目模型提供器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L73)和当前 SDK 构造模型对象，未联网。模拟开启个人技能、关闭跨会话记忆，初始平台工具为空，实际附加的四项工具说明及输入结构估算为 1,121 字符。输入为 `S1`。给定[候选查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L123)已把 S1 排在首位，接下来是 S2、S3、S4。各编码为 `personal_` 加 32 位数字，摘要分别为 320、8、8、8 个英文字母。

| 最近内容估算字符数 | 窗口 8,192 时的候选预算 | 当前顺序实际装入 | 把短摘要排在前面，实际装入 | 按原顺序试算，超长时仅给名称和编码 |
|---:|---:|---|---|---|
| 0 | 542 | S1、S2 | S2、S3、S4 | S1、S2 |
| 1,400 | 367 | 无 | S2、S3、S4 | S1 简版、S2、S3、S4 |
| 2,000 | 292 | 无 | S2、S3、S4 | S1 简版、S2、S3 |
| 3,400 | 117 | 无 | S2 | S1 简版 |
| 5,200 | 30 | 无 | 无 | 无 |

本机 SDK 读取两种测试配置时，一种没有正的窗口值，由项目回退到 8,192，另一种返回 128,000，后者五组都放得下全部候选。数字描述本次项目读值，不代表厂商承诺容量。上表最后一列只做内存试排。简版一行 76 字符，三条短记录各 97，恰好用完 367。这里按项目方法估算候选行字符，不能当作实际 Token 计费或完整请求长度。

- **统一方案。** 使用本轮实际模型的上下文信息，给用户要求、工具、回答和继续检索的说明留出空间。候选按相关性排列，完整记录放不下时保留名称与编码，细节走现有 `skill_details`。连简版也放不下时，保留按名称检索的明确指引。多个同名结果通过详情区分。个人技能不提供业务授权。
- **小改。** 只在现有装入方法尝试简版并保留搜索提示。没有额外分类模型请求，也无需改技能存储。单纯优先短摘要会让本例每次都看不到 S1，不推荐。
- **建议。** 比较模型路由之前先用同样的候选和历史控制输入，分开统计提示里有没有、能否检索回来、是否选对和最终任务是否完成。实际接入还需覆盖超长名称、重复名称、极小预算和真实模型。暂不能用本表为更贵模型或切换策略背书。

## 证据边界

项目基线 `c10dac5`，使用现有编译类、JDK 21 JShell、[项目测试表结构](../../management-service/src/test/resources/schema-h2.sql#L26)、内存 H2 2.3.232 PostgreSQL 模式、MyBatis 3.5.17、Mockito 5.14.2 和 [AgentScope 版本配置](../../pom.xml#L34)对应的 core 2.1.0-beta2。未重新编译，未连接实际业务库、服务或模型。

- 11、12 使用实际授权服务和仓储。来源查询临时装入内存中的 MyBatis。技能创建、更新、发布、归档调用项目服务和事务，审计写入由替身承担，角色变化在测试库中构造。
- 19 复用会话查询、记录技能和结束轮次的 Mapper 语句。数据库时钟换为 `CURRENT_TIMESTAMP`，开轮对已有行用等价更新模拟 PostgreSQL 写入。聊天存在性、个人条目和部分设置使用替身。未启动浏览器或完整确认服务。
- 20 使用实际提示组装和工具定义，候选顺序、历史长度、配置来源使用替身。隔离试验未改项目代码和配置，未新增测试脚本。
