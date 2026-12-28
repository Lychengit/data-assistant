# 补跑时“昨日”按哪天算，积压会让谁等

[返回本轮总览](research-followup.md) · [期次与补跑策略试验](research-delivery-evidence.md#06-补跑时昨日是哪一天) · [数据晚到与更正](research-monitoring-decisions.md)

**现有代码已经把原计划的当地日期写入定时执行的系统提示词。** 12 月 10 日的任务延后到 13 日补跑，Agent 看到的“今天”仍是 10 日。按这个基准推算的“昨日”是 9 日。项目没有给业务接口自动填入 9 日，无法据此保证模型最终选对了参数。

## 从登记到生成模型请求

[登记期次](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L134)保存该期计划时刻和时区。[启动](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L230)把当地计划时间写入任务文字。[构建请求](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L923)时，普通聊天传当前时刻，定时执行传本期的时刻和时区。[日期计算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java#L44)列出今天、本月、上个月、上周、季度和最近七天。[AgentScope 适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L356)把这段提示传入运行时。

直接调用项目 `ChatService.runRequest`，读取生成的请求。将执行截止设在计划日之后，检查两个时间是否互相影响。表中日期按 2026 年，截止列用上海时间。

| 原计划时刻 UTC | 期次时区 | 执行截止 | 提示词中的今天 | 上个月 | 按今天推算昨日 |
|---|---|---|---|---|---|
| 12 月 10 日 00:00 | 上海 | 12 月 13 日 09:15 | 12 月 10 日 | 11 月 | 12 月 9 日 |
| 9 月 30 日 16:05 | 上海 | 10 月 3 日 09:15 | 10 月 1 日 | 9 月 | 9 月 30 日 |
| 同一时刻 | 洛杉矶 | 同上 | 9 月 30 日 | 8 月 | 9 月 29 日 |
| 12 月 31 日 15:55 | 上海 | 次年 1 月 2 日 00:25 | 12 月 31 日 | 11 月 | 12 月 30 日 |

最后一列为人工对照。截止时间只用来检验请求字段，没有修改系统时钟。现有[医生绩效查询](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L63)直接使用传入月份。同一瞬间，若用户在洛杉矶收报告，但要按上海医院的月份统计，仅依靠计划时区可能差一个月。

**取舍。** 正式监测建议分别保留收取时间的时区和业务统计时区，业务端按已确认规则计算并回显本期起止、对照期和数据截至，完成后核对实际取数范围。迟到复查引用同一业务期间，更新数据批次。普通聊天计划可先沿用现有日期提示，额外回显本次实际查询期间。若指令明确要求“执行时最新情况”，应按业务源实际截至说明新鲜度，不能把计划日当作数据截至。规则未明确时不宜声称已按医院日期核实。

## 一份积压会占用多少次扫描

[部署脚本](../../deploy/xxl-job/agent-scheduled-task-job.sql#L11)预设 XXL-JOB 每 5 秒触发一次，错过的扫描不追加。补跑由应用按计划配置处理。[每次扫描](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskJob.java#L22)先处理过期领取和撤权，再最多登记 32 个期次，最后尝试领取最多 8 次。[候选查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L104)按最早待执行时间排序。积压计划刚登记一期，下次时间仍可能早于其他人的计划。

模拟一个实例，A 每分钟逐期补跑，B 属于另一用户，08:00 首次到期。从 08:00 开始，每轮推进 5 秒。调用实际 `scan` 和 `enqueue`，以登记 B 的首次插入请求为准。

| A 最早待登记时间距 08:00 | 当前逐期补跑 | A 只补最近一期 | 模拟本轮优先不同计划 |
|---|---|---|---|
| 32 分钟 | 第 2 轮，+5 秒 | 第 1 轮 | 第 1 轮 |
| 128 分钟 | 第 5 轮，+20 秒 | 第 1 轮 | 第 1 轮 |
| 240 分钟 | 第 8 轮，+35 秒 | 第 1 轮 | 第 1 轮 |

240 分钟这一组，当前顺序到第 8 轮累计登记 242 条。若硬限每个计划每轮一条，B 能在第 1 轮登记，但 8 轮累计仅 9 条。改成先选本轮还没处理的计划，再把空余名额给仍积压的计划，B 在第 1 轮第 2 个登记，8 轮仍累计 242 条。

**建议保留用户选择的补跑策略。** 有跨计划时效要求时，可在原有每轮 32 个名额中先分配给不同计划，余量继续按最早时间处理，保持逐期短事务。实际落地前需检查查询计划、超过 32 个活跃计划以及多实例同时扫描的表现。此方法尚不保证用户之间公平。小改可先监测从计划时间到登记、从登记到启动的两段等待，只有明确可跳期的计划才选最近一期。上表只测第一段，未计入模型耗时、聊天占用、用户配额和[前一期未结束的限制](research-monitoring-decisions.md#等数时推迟老期次会挡住下一期)。

## 同一个当地时刻会出现两次吗

在纽约时区，用项目[一次性解析](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L199)和[周期计算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L225)做边界对照。仅适用于存在相应时钟变化的时区。

- 2026 年 3 月 8 日当地没有 02:30。每日 02:30 从 7 日直接到 9 日。当天 00:05 提交一次性 02:30 会得到 03:30。当天 04:10 只填 02:30，实测排到次日 **03:30**。原因是先将当天不存在的 02:30 调整为 03:30，再对调整后的时刻加一天。
- 11 月 1 日有两次 01:30，对应 05:30 UTC 和 06:30 UTC。逐期补跑会登记两次。只补最近一期时，若两次都过了才扫描，会登记后一次。若在两次 01:45 分别扫描，即便只补最近一期也会各登记一次。[期次唯一约束](../../deploy/migrations/V40__agent_scheduled_tasks.sql#L54)按真实时刻区分，两条都合法。
- 实调[聊天标签](../../web/src/lib/turn.ts#L144)和[计划页时间函数](../../web/src/views/MyPlansView.vue#L50)，两条分别都显示为同一个 01:30，用户无法从标签判断哪一条较早。

若日报承诺每个业务日一次，应按本人、计划、统计对象和业务期间识别同一份日报，另保留明确更正的路径。普通 Cron 保留每个真实时刻的语义。小改可先在预览与历史遇到歧义时显示 UTC 偏移，时分顺延时从次日原始时分重新解析。无需为当前上海时区强制增加额外步骤。

**证据范围。** 基线 `c10dac5`，JDK 21、Spring 6.2.1。请求、日期、扫描和调度四份源码在内存编译得到的 10 个类与加载文件逐字节一致。用内存替身提供计划、时钟、事务、领取空结果和工具目录，按现有排序模拟到期选择。候选优先顺序仅改替身。网页函数在 Node 中用项目 TypeScript 直接执行。未连接数据库、调度中心或模型，未验证生产吞吐、真实业务取数与手机显示。官方资料见 [Spring CronExpression](https://docs.spring.io/spring-framework/docs/6.2.1/javadoc-api/org/springframework/scheduling/support/CronExpression.html)、[Java 21 时区与本地日期](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZoneId.html)和[跳时、重复时刻的解析规则](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZonedDateTime.html)。
