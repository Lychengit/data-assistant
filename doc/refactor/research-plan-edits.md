# 07 计划修改遇到调度推进，修订号能保护什么

[返回本轮总览](research-design-checks.md) · [上轮修改与补跑](research-report-options.md) · [产品取舍](product-decision-options.md)

**建议先复用计划表的 `config_revision` 防止旧表单覆盖新配置。** 只改标题时，调度刚好登记了一期，仍可继续保存。若用户同意的是“跳过 2 日和 3 日两份日报”，还要在保存时核对这两份是否仍未登记。只比修订号无法确认这件事。

## 预览返回的修订号不能直接用作保存条件

[计划列表](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L218)返回已保存修订。[预览](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L131)也调用[计算配置](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L194)，生成旧修订加一的候选值，未写库。[网页](../../web/src/views/MyPlansView.vue#L91)目前只取预计时间，[修改参数](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L204)也尚未要求修订号。

同一账号先读修订 1，预览指令 B 得到 2。另一个窗口抢先保存指令 C，库中变成 2。分别从头做两次试验，模拟加上锁内比对。

- 带原先读到的 1 保存 B，检测到冲突，保留 C。
- 误带预览得到的 2 保存 B，比较通过，C 被覆盖为 B，修订变成 3。

建议网页与聊天都从打开或读取计划时保留原修订，预览明确区分“依据哪个修订”和“预计下次时间”。预览和保存发现原修订过期时展示差异，保留草稿。不能自动换成最新修订再替用户提交。

## 登记与编辑同时发生

合成上海时间 2026 年 6 月 3 日 08:07。原计划每天 08:00 执行 A，修订 1，逐期补跑，最早待登记 1 日。先让调度事务登记 1 日但暂不提交，另一个线程保存 B，同时带回未改动的 Cron 和时区。两次都从 H2 会话表观察到一个等待者。释放首个事务后，继续扫描到无到期任务，以实际读回的期次为准。

| 两个事务的顺序 | 保存后最早待登记 | 1 日 | 2 日 | 3 日 |
|---|---|---|---|---|
| 调度先锁，现行保存 | 4 日 08:00 | A，修订 1 | 未登记 | 未登记 |
| 调度先锁，候选处理忽略同值排期 | 2 日 08:00 | A，修订 1 | B，修订 2 | B，修订 2 |
| 编辑先锁，候选处理。首次扫描跳过，提交后再扫 | 1 日 08:00 | B，修订 2 | B，修订 2 | B，修订 2 |

[调度登记](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L226)在同一事务插入期次并[推进下次时间](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L119)，修订仍为 1。[修改](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L119)拿到锁后能读到新位置，但[当前重算条件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L175)只看是否传了时间字段。因此即使行锁正常工作，仍会跳过未登记的期次。

## 哪些变动需要重算

下面每组独立重置，先登记 1 日再修改。除特别说明外，指令改为 B。

| 修改内容 | 实测及取舍 |
|---|---|
| 省略排期、重传同值、连指令都不改 | 省略时保留 2 日。后两种按现行逻辑均跳到 4 日，修订升到 2。候选处理保留 2 日，全部相同时跳过更新，修订仍为 1 |
| 每天 08:00 改写成 `0 0 08 * * ?` | Spring 6.2.1 解析后与 `0 0 8 * * *` 比较相等。候选按相等处理，保留 2、3 日 |
| 每天改为周一至周五 | 两个规则从试验时刻推算的下一次均是 4 日 08:00，但 Spring 比较不等。不能仅看下次时间判断规则是否相同 |
| 改为每天 09:00，或只把时区改为曼谷 | 实际分别排到 3 日 09:00 上海、3 日 08:00 曼谷。旧排期 2、3 日均未登记。只忽略同值排期不能解决真正改期时的积压取舍 |
| 调整补跑方式为最近一期并改指令 | 保存时仍指向 2 日。再次扫描登记 3 日 B，修订 2，`skipped_from` 为 2 日。影响预览还应覆盖补跑策略 |
| 同一修订，额外强制比较打开时的下次时间 | 调度已把 1 日推进至 2 日，真实改期和省略排期的普通修改都被拒。只在用户决策依赖具体日期时检查这项 |

单独调用[切换接收聊天的更新](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L123)，修订和时间都没变。后续普通编辑保留了新的聊天。若未来用户需要确认具体投递目标，还应复核当前聊天归属和目标，不能把修订号当成投递凭证。

## 两条可选路径

1. **统一处理。** [网页](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L54)与[聊天](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L98)共用计划修改逻辑。先验证字段、权限和本人计划，再在原短事务里比较已读修订。周期计划按解析后的 Cron 和时区标识判断，保留恢复时重新排期及[撤权后不补跑](../../deploy/migrations/V54__scheduled_owner_user_id.sql#L69)规则。一次性时间按具体时刻处理，只有时分时沿用次日规则。真正改期或改变补跑范围时，列出已登记、未登记、未来首次执行。若用户按具体日期作了选择，提交时按数据库当前时间重算影响范围，变了就重新展示。即使游标没动，跨过执行点也可能改变范围。若要求未登记旧期严格沿用旧定义，需保留按生效时间可定位的旧规则或延后生效到积压登记完毕，避免在编辑事务中遍历长积压。
2. **小改。** 网页只交修改过的字段，服务端也忽略相同排期，两个入口仍应携带已读修订。沿用“已登记保留，未登记按保存时规则处理”。真实改期若存在积压，明确告知未登记旧期会跳过，保存后回显实际下次时间。无需增加版本表，代价是不能按原日期还原旧定义。若业务不能接受跳过，先阻止该次改期，待已到期的任务登记后再改。

**建议先讨论真实改期时能否跳过未登记的旧日报。** 两种路径都能复用已有修订字段。普通编辑无需新增调度版本号。

**验证范围。** 基线 `c10dac5`。JDK 21、Spring 6.2.1、MyBatis 3.5.17、H2 2.3.232 内存库。调用项目预览、修改、登记及 Mapper。为在 H2 运行，内存 XML 固定时钟，将账号锁改为 `FOR UPDATE`，去掉 PostgreSQL 插入冲突子句，保留期次唯一约束。候选处理仅在内存模拟修订、时间比对和同值省略。并发样本只覆盖计划锁，未验证 PostgreSQL 隔离、重复插入、真实权限、模型或调度中心。官方参考为 [Spring CronExpression](https://docs.spring.io/spring-framework/docs/6.2.1/javadoc-api/org/springframework/scheduling/support/CronExpression.html) 和 [PostgreSQL 行锁与 SKIP LOCKED](https://www.postgresql.org/docs/current/sql-select.html#SQL-FOR-UPDATE-SHARE)。表达式比较结论限本机版本和上述样本。
