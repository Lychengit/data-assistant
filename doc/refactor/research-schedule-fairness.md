# 定时任务排队，先分清谁在等哪一步

[返回本轮总览](research-methods.md) · [上一轮两个计划的对照](research-schedule-time.md#一份积压会占用多少次扫描) · [等待数据与后期领取](research-monitoring-decisions.md#等数时推迟老期次会挡住下一期)

**建议暂缓把“每轮优先不同计划”直接用作通用改法。** 一个用户有 64 个不同的积压计划时，这样排仍可能用完其他用户的登记机会。即使已经登记，前面 8 次领取都遇到忙碌的聊天，本轮就没有机会再拿下一项。另有一个更直接影响体验的问题，后台任务和用户发消息会用到同一账号的轮次额度。

## 登记阶段，超过 32 个计划时会怎样

[扫描入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskJob.java#L22)每次最多登记 32 项。[候选](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L104)按最早的下次执行时间和计划编号排序。用项目扫描和补跑方法，模拟单实例从 08:00:30 起每 5 秒扫描一次。每个旧计划从 07:56 开始每分钟逐期补跑，最初各有 5 期。B 是另一用户 08:00:30 到期的一次性计划。

下表为 B 的**首次登记轮次**。每轮内优先某一类候选时，有余量仍会回头补旧期。跨轮方法把尚未分配过名额的账号排在前面，其他账号按上次获分配的先后轮转，同等条件仍按原顺序。

| B 前面的积压 | 当前排序 | 本轮优先不同计划 | 本轮优先不同账号 | 跨轮按账号轮转 |
|---|---:|---:|---:|---:|
| 1 个账号，8 个计划 | 2 | 1 | 1 | 1 |
| 1 个账号，32 个计划 | 6 | 6 | 1 | 1 |
| 1 个账号，64 个计划 | 11 | 11 | 1 | 1 |
| 64 个账号，各 1 个计划 | 11 | 11 | 11 | 3 |

64 个账号那组，B 当前排在第 321 个，跨轮方法排第 65 个。第 11 轮与第 3 轮在模拟时钟下分别为 50 秒和 10 秒。仅在每轮开始时清空“已服务账号”集合，会反复优先取到仍有更早积压的账号。

**反向对照。** 一个老账号积压 31 期，连续 10 轮，每轮再来 32 个从未登记过的新账号，各有 1 期。当前排序登记老账号 31 期、新账号 289 期。优先尚未获分配的账号则为 1 期、319 期，老账号后 9 轮没有进展。模拟每 8 个名额中先按原顺序取 1 个，其余轮转，老账号每轮最多在这 4 个保留名额中取得进展，10 轮累计为 31 期、289 期。三种方法总数都是 320，仍有 31 期积压。将每轮新增改成 28 期，三者在 10 轮内均清完。保留比例只用于试验，长期输入占满容量时仍须控制新增或提高有效处理能力。

## 领取阶段，为什么已登记仍可能等

[领取查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L149)按可领取时间、计划时间和编号排序。[进入聊天](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L206)之后才检查忙碌及额度。忙碌时[推迟 10 秒](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L232)，刚才的领取已占了本轮 8 次中的一次。

另起一组试验，64 个已排队的不同计划比 B 早 1 分钟，目标聊天均被占用，B 自己的聊天空闲。用项目会话锁实际拦住这些计划。表中为 B 首次到达绑定步骤的轮次，未启动模型。

| 前面 64 项的分布 | 当前排序 | 本轮优先不同账号 | 本轮优先不同聊天 |
|---|---:|---:|---:|
| 另一账号，同一忙碌聊天 | 9 | 1 | 1 |
| 另一账号，64 个不同忙碌聊天 | 9 | 1 | 9 |
| 与 B 同账号，64 个不同忙碌聊天 | 9 | 9 | 9 |
| 64 个不同账号，64 个忙碌聊天 | 9 | 9 | 9 |

再用独立循环调用同一领取和聊天检查方法，最多让 8 项走到绑定，遇到延期允许多取候选。每轮尝试上限从 8 增至 16、32 时，B 分别在第 9、5、3 轮到达绑定。到该轮结束为止，累计延期次数也从 71 增至 79、95。只放宽尝试次数会增加反复领取、生成凭据和写回延期的工作，需同时限制尝试次数与本轮耗时。

## 同一用户的后台任务能否挤掉手动提问

**可以在模拟条件下复现。** [定时执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L223)在绑定前，[实时提问](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L409)在生成本轮聊天连接凭据前，调用同一限流器。[默认设置](../../agent-service/web/src/main/resources/application.yml#L35)每分钟 30 次，[Redis 计数键](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/RedisTurnLimiter.java#L50)按登录名和分钟生成，不区分会话和发起途径。

- 同一计数窗口内安排 32 项，每项聊天空闲，四次扫描。前 30 项进入绑定，后 2 项因轮次额度延期。随后同一用户在另一个空闲聊天发消息，实际 `startTurn` 抛出 429。另一用户的额度检查仍通过。试验故意让绑定返回未成功，说明额度计算早于确认启动。没有产生 30 次模型调用。
- 单独让 8 个任务都碰到忙碌聊天，记录到 8 次延期，计数调用为零。再把账号额度预先用完，8 次候选都触发额度检查并延期，另一账号的 B 要等下一轮扫描。

## 方案与取舍

**统一处理。** 保留同计划先后顺序、执行权限、领取批次及原会话锁。若实测存在跨用户延迟，登记与领取分别按账号主键保留最近分配顺序，兼顾最老等待项。多节点需在共享存储中以短事务协调，不能只记在某台机器。领取后若确认某聊天繁忙，本轮先避开同一聊天。确认账号超额时先避开该账号，释放空余机会给其他候选。忙碌预判不能替代最后的会话锁。增加账号协调写入和候选查询后，需实测锁竞争与现有时间索引的利用情况。即使排队公平，仍需单独决定是否在原总额度内给手动提问预留名额。

**小范围。** 先分开记录到点至登记、登记至首次领取、延期原因、绑定至真正启动及手动提问被限次数。[现有字段](../../deploy/migrations/V40__agent_scheduled_tasks.sql#L34)中的 `ready_at` 会被改写，`started_at` 在[绑定时](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L197)写入，无法据此还原全部等待。可先在现有调用处采集耗时和原因，不增加新队列表。若主要问题是提问被限，优先讨论给后台增加同窗口子上限，与总量一起原子判定，保留手动请求空间。代价是闲时部分总额度用不到。若主要问题是大量忙碌延期，先试本轮跳过已知忙碌目标和有限补取。暂不承诺跨节点公平，也不自动改变用户选定的逐期补跑规则。

**验证范围。** 基线 `c10dac5`。JDK 21 直接调用项目 `ScheduledTaskJob.scan`、`ScheduledTasks`、`ChatService`、进程内会话锁和两种限流器。Mapper、事务、会话目录和 Redis 递增结果为内存替身，登记按源码顺序模拟，领取样本每计划仅一期，同时间候选使用固定次序。候选改法仅在内存对照。未测真实 SQL、网络、分布式并发、模型和用户流量。官方参考为 [PostgreSQL 行锁与跳过已锁行](https://www.postgresql.org/docs/current/sql-select.html#SQL-FOR-UPDATE-SHARE)及 [Amazon SQS 对共享队列中不同用户等待时间的处理](https://docs.aws.amazon.com/AWSSimpleQueueService/latest/SQSDeveloperGuide/sqs-fair-queues.html)。前者用于减少争锁等待，后者提供分别观察拥挤用户、普通用户和在途工作量的思路。
