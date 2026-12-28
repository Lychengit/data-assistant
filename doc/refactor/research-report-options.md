# 固定报表的修改、补跑和聊天交付

[返回本轮总览](research-choice-trials.md) · [方案选择表](product-decision-options.md) · [上轮附件异常试验](research-scheduled-recovery.md)

**建议把查询条件、报告版式、期次交付分别讨论。** 用户说“以后把日报里的前 20 名改成前 10 名”，如果数据库本来就只查前 20，且下游用这些人计算合计，改动可能涉及统计范围。若只想缩短显示名单，应保留全量合计，只改展示。另一个决定是“以后”是否包括停机期间已到点却未登记的日报。

本轮继续核对 04 常用分析、06 条件监测、07 定时交付、08 个人工作中心、16 报告编辑、18 个人看板。范围为代码基线 `c10dac5`，验证以下项目方法和查询，不代表已接通固定报表。

## 如何核对

- 通过标准输入运行 JDK 21.0.2 与 JShell。用内存编译复核 `ScheduledTasks`、`ScheduledChatHistory`、`ScheduledTaskEndpoints` 和 `ScheduledTaskMapper`，生成的 26 个类文件与实际加载文件逐字节一致。用本机 Node.js、项目 Vue 与 TypeScript 依赖在内存中解析页面脚本，直接调用表单和日期函数，禁用挂载取数。
- 用 Spring 6.2.1 的事务管理及 MyBatis 3.5.17 加载[仓库 Mapper](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L99)。在 H2 2.3.232 的 PostgreSQL 模式下建立最小内存计划表，实际执行 `insertTask`、`lockTask`、`modifyTask` 和 `advance`。替身提供时钟、测试账号与许可、到期行，以及登记期次的成功回执。登记次数按 Java 传给 `insertRun` 的参数统计。
- 未操作项目数据库。领取、期次插入、历史列表和聊天记录等依赖 PostgreSQL 的语句仅用 MyBatis 展开核对。没有验证真实锁竞争、权限链、浏览器操作、调度中心、持久提交、双节点切换、对象存储或真实模型。未改动业务代码和回归脚本。

## 已到时间但还没登记的日报用哪个版本

原计划按上海时间每天 08:00 查前 20 名，修订 1，补跑策略为逐期。最早待处理的是 6 月 1 日。模拟数据库时间为 2026 年 6 月 3 日 08:07。每组单独初始化，调用实际预览、修改与到期登记方法，直到没有到期项。

| 在 3 日提交的操作 | 实际传给期次登记的指令和修订 | 下次时间 |
|---|---|---|
| 改成前 10 名，不传时间字段 | 1、2、3 日均用前 10 名，修订 2 | 4 日 08:00 |
| 先登记 1 日，再按上行修改 | 1 日为前 20 名，修订 1。2、3 日为前 10 名，修订 2 | 4 日 08:00 |
| 改成前 10 名，同时传回未变化的 Cron | 1、2、3 日都没有登记请求 | 4 日 08:00 |
| 改成前 10 名，同时传回未变化的上海时区 | 1、2、3 日都没有登记请求 | 4 日 08:00 |

决定差异的是[修改计划时是否重算时间](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L175)。不传时间字段且没有从暂停中恢复时保留原游标，提交 Cron 或周期计划时区时按当前时间重新算，哪怕值没有变化。[到期登记](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L226)使用登记时的指令，[写入期次](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L134)保存当时的修订、时区和指令。已登记期次保留原值。仅仅到了 8 点还无法判断它用哪个版本。

[网页表单](../../web/src/views/MyPlansView.vue#L81)选择“保持当前时间”不发 Cron 和时区，选择“指定 Cron 表达式”则会发送填入的表达式。[聊天修改接口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L98)同样调用 `modify`，是否重传字段取决于本次输入。此处未观察真实模型会选择哪种传法。

再做两次边界对照。

- **预览和保存跨过整点。** 同一条 Cron 在 3 日 07:59:59 [预览](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L131)为当天 08:00，08:00:00 保存得到次日 08:00。预览只能代表当时的计算。应在保存后回显真正的下一次时间及对积压期次的影响。
- **先暂停再恢复。** 先登记 1 日，暂停后调用 `enqueue` 返回假。恢复时下次时间跳到 4 日，未登记 2、3 日。1 日已提交过登记请求。[领取条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L149)会检查当前计划未暂停、期次未撤权及其他执行条件，未要求修订与计划相同。人工暂停不能等同于取消已登记的旧期次。是否随后执行仍要看实际状态，本次没有领取。

**待讨论。** 比较贴近“以后”的做法是明确区分已登记、到点未登记和未来三组。若要求按原日期出旧版，须保存能按日期还原的完整规则或先确定旧期次，单靠递增修订号不够。若允许统一按新规则补跑，改动较小，但应告知受影响日期。建议相同时间参数不要隐式改变补跑，只有用户选择重新排期时才有意跳过旧期。正常授权撤销后不补跑的既有规则继续保留。

## 另一台设备只改标题会怎样

[编辑器](../../web/src/views/MyPlansView.vue#L71)复制一份计划。即使只改标题，[实际组装请求](../../web/src/views/MyPlansView.vue#L81)仍包含指令和补跑策略。[更新参数](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L204)没有用户打开时的修订号。[写入](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L113)按计划和本人定位。当前行锁能串行执行两次保存，但无法得知第二份表单是何时打开的。

| 同一账号的两个编辑动作 | H2 中读回的标题 | 指令 | 补跑 | 修订 |
|---|---|---|---|---:|
| 两端都先打开原表单 | V1 | 前 20 名 | 逐期 | 1 |
| 第一端修改指令和补跑策略 | V1 | 前 10 名 | 仅最近 | 2 |
| 第二端用原表单只改标题并保存 | NEW_TITLE | 前 20 名 | 逐期 | 3 |

用实际 Vue 函数取得请求字段后，在服务层输入相同字段组合，按上述次序逐次保存。测试中标题和指令为合成标识。无需两次写入同时发生，即可观察到后一次提交带回了旧指令。这是模拟输入复现，未断定真实用户遇到过。

**取舍。** 高频固定报表建议网页及聊天修改都携带已读计划修订，服务在已锁定的本人计划上比对，过期提示查看差异，保留未提交草稿。沿用[计划列表的修订号](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L218)，不要给普通查看和调度推进增加编辑确认。小改可先让网页只交用户确实修改的字段，可以防止改名覆盖无关项，不能处理两端都改指令。两种做法都还需处理预览与保存跨整点的问题，计划修订不等于时间游标。

## 没有模型回复的固定报告能直接出现在聊天吗

**只登记成功期次和附件，缺少对应聊天轮次时，当前聊天投影没有生成这条报告。** [聊天历史](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L186)调用 [ScheduledChatHistory.project](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L33)。已有[轮次标识](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L126)用于把任务状态和文件接到对应消息上。以下直接传入合成事件，文件标识和名称仅为模拟值。

| 输入状态和对应历史 | `hasAnswer` | 聊天投影结果 |
|---|---|---|
| 成功，有附件，找不到该轮 | 否 | 0 条 |
| 成功，有附件，非空正文 | 是 | 正文、计划标签、附件、结束 |
| 成功，有附件，只有工具事件或正文后才有工具 | 否 | 已有事件、计划标签、附件、结束 |
| 成功，有附件，工具之后另有正文 | 是 | 工具、正文、计划标签、附件、结束 |
| 失败或结果未知，无对应轮次 | 否 | 各有一条计划标签、错误和结束 |
| 运行中，无对应轮次 | 否 | 0 条 |

表中状态是主动注入的对照值。[当前正常结案](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811)还检查正常结束、工具失败和持久历史中的最终答复。表中部分成功组合不会由该路径直接产生。未来程序直接出报时，若仅写文件和成功状态，仍需解决用户如何在原聊天找到它。不能伪造模型消息或放松所有通用任务的结案判断。

## 工作中心和看板应显示哪个时间

同一个 `2026-06-03T00:00:00Z`，期次时区是上海，后来把计划时区调到洛杉矶。实际调用[聊天事件映射](../../web/src/lib/turn.ts#L144)得到“计划 2026/6/3 08:00”。用[计划历史页当前传参](../../web/src/views/MyPlansView.vue#L205)调用其日期函数得到“2026/6/2 17:00:00”。两个时刻相同，显示日期不同。

[跨计划历史与单计划历史](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L78)返回计划时间及修订，均未带期次时区、附件编号和发布时间。[聊天查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L268)则带三项。展示历史时建议优先标出本期业务日期、期次时区、数据截至和实际发布时间。不能按今天的时区倒推昨天的报表，也不能把最近一期失败隐藏在较早的成功件后面。只为找回报告时，先补已有历史和原聊天跳转；频繁要求重新筛选或取最新数时才考虑看板。

## 哪些步骤可以不调模型

- **统一方案。** 固定报表由业务端提供经过授权的只读查询，计划保存允许变化的条件、业务时区和版式，登记时确定本期使用的定义。通过已绑定会话且运行中的后台身份，经网关查完整业务数据。监测条件未触发时仅留检查记录。固定模板按同批数据渲染并发布独立的本期说明和文件引用，原聊天与工作中心读取同一结果，取用时重新核权。普通计划仍用自然语言自主选择技能。代价是增加明确的执行与回放路径、修订检查和失联核实。
- **小范围。** 保留现有 Agent 轮次，由固定程序负责计算和版式，先补修订检查、必交附件核实和历史展示。模型给出最后说明，仍有推理成本，可先验证用户是否真正需要稳定版式与交付。若用户明确要求解读，缺解读不应报全部完成。
- **不越过的边界。** 只有规则明确、数据齐备、服务能提供全量可信结果时，程序才可能独立完成检查和报表。条件不明、自由选技能、跨资料解释等仍需要模型或用户判断。网关[后台资格](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L18)和业务数据范围继续生效。补件不能重放写操作。等迟报时不长期占用会话或持有事务。此轮未测实际费用、交付延迟及跨节点恢复。

**建议下一步先决定**　模板改动是否影响到点未登记期次，用户要准点说明还是等数据齐备，成功报告是否必须有解读，以及个人首页优先显示最新数据还是最近交付件。再用正式测试库核对修改与登记同时发生、暂停恢复、跨日改时区、无模型结果回放、撤权及失败补件。
