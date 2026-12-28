# 条件监测何时静默，晚到数据何时补发

[返回本轮总览](research-workflows.md) · [原交付与恢复路径](research-delivery-evidence.md) · [上轮计划修改](research-plan-edits.md)

**建议先区分“已核对且正常”“还没拿到可信数字”和“已提醒后数据被更正”。** 例如用户只想在昨日门诊人次比上周同天下降超过 20% 时收到提醒。数据齐全且没有越限，历史留一条检查记录，聊天保持安静。统计还没报齐，显示待数据。原先已提醒下降 21%，同一天补报后实际只降 19%，应指明原提醒被更正。换到下一个业务日回升才涉及“恢复正常”的提醒。

## 六个业务日，三种提醒办法

用内存事件逐条计算，按业务日分别判断。假设两期范围、时区和单位一致，基期为正数，判断式为 `本期 × 100 < 基期 × 80`。齐备批次有可排序的合并修订号，任一期更正都会更新。相同批次重读不再投递已发内容，旧修订晚到不覆盖新修订，明确投递失败允许重试。示例时间和规则均待讨论。

| 日 | 模拟收到的数据，默认基期 100 | 09:00 前首批齐备即定 | 09:00 取当时最新齐备值 | 08:00 开始，跟踪更正至 12:00 |
|---|---|---|---|---|
| A | 08:00 缺数，08:10 为 79，重复一次，再报 78、81，最后重放旧版 78 | 提醒 | 静默 | 提醒一次，81 时发一条更正 |
| B | 09:00 仍缺数，11:20 首次齐备为 75 | 缺数 | 缺数 | 11:20 补报 |
| C | 08:00 为 80，08:20 基期从 100 更正为 105 | 静默 | 提醒 | 08:20 提醒 |
| D | 08:00 为 79，此时投递明确失败，08:03 重试成功，08:05 同批再查 | 提醒一次 | 09:00 提醒一次 | 提醒一次 |
| E | 09:00 缺数，12:10 才齐备为 72 | 缺数 | 缺数 | 窗口结束，未自动补报 |
| F | 齐备为 80 | 静默 | 静默 | 静默 |
| **实际模拟的聊天消息数** | 缺数单列在工作中心 | **2 条，A、D** | **2 条，C、D** | **5 条，含一条更正和一条补报** |

仅比较消息总数会忽略 A、C 的差异。若允许等齐再报，定点汇总更安静。若错误提醒会改变当天工作安排，限时更正更有价值。C 说明只判断本期数是否变化会漏报。业务端没有可信批次或完整性标志时，不宜承诺自动更正。当前[医生演示接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L96)也不能提供这组逐日事实。

## 现有代码的三个限制

### 等数时推迟老期次会挡住下一期

[领取条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L149)先查本期是否到了可领取时间，还会检查同计划是否有较早的未结束期次。内存库放入 1 日和 2 日两行，1 日的可领取时间延至 4 日，2 日已到期，3 日执行候选查询。旧期为排队、运行、待确认或结果未知时，均得到 0 条。旧期为成功、失败、超时或已核实时，均得到 1 条。

[普通会话结束](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L822)要求有完整回复，[重启恢复](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L307)也核对正文。[成功结案](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L256)会登记发布时间。不能单让模型不说话，也不能把所有无正文的结果都算已送达。

### 最近检查、最近成功和最近交付可能各是一天

向内存库写入四条本人历史。4 日失败，3 日成功无附件，2 日待核实后改为已核实，1 日成功有报告、5 日才发布。按计划时间读回顺序为 4、3、2、1。另加 100 条较新的失败记录后，[网页单计划历史](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L45)使用的 SQL 只返回最近 100 条，成功数为零。[按游标读历史](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L89)继续读取仍找到早先两条成功记录。另一账号查 1 日游标和附件名都返回空。

工作中心建议并列展示最近检查、当前待处理项和最近已发布的合格报告。服务端按相应条件分别查询，别在首页记录里找最后一次成功。看板按业务期间展示最近可用值和数据截至时间，旧日报补发不能顶掉新一期。若今天正常静默，保留今天的检查结论，上一条提醒仍标原日期。[页面状态函数](../../web/src/views/MyPlansView.vue#L46)实测对 `timed_out`、`resolved` 直接显示代码，展示时补上“执行超时”和“已核实”。

### 原地改文件未必能让聊天看到更正

[当前登记附件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L280)要求运行中且没有旧附件。为检验未来方案，在内存库直接替换已发布记录的文件编号、文件名和发布时间。[聊天查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L268)能读回新文件名，但同一行的执行编号、状态和尝试次数没变，轮询修订也没变。另改一行状态后修订才变化。独立运行[页面轮询函数](../../web/src/views/ChatView.vue#L321)，相同修订触发 0 次重读，变化后触发 1 次。此处模拟的是尚未开放的替换操作。

建议把改措辞的私人草稿和重新发布的业务更正分开。正式更正保留原件、关联原通知和新依据，并让聊天读取及轮询修订同时涵盖新发布记录。用户可以核实哪条结论被更正，后续打开旧件仍能看到更正提示。

## 接入取舍

- **统一方案。** 06 复用现有计划、领取和后台授权，每次只做一次短检查。独立记录业务期间、规则、两期数据修订、齐备程度、判断和下次复查时间。待补录时结束本次检查并释放资源，后续按已有调度入口领取复查，每次重新核权。07 仅在需要交付时生成用户可见的发布记录。一次判断可有原报和后续更正，按本人、监测项、业务期间、判断所用修订和通知类型防重。重复判断同一异常不新发，投递未知先核实。08、18、16 分别复用检查、发布、原件和更正关系。需一并调整结案、重启恢复和状态约束，保留普通计划对完整回复的要求。检查静默时不触发聊天刷新。
- **小改。** 选已有可靠齐备标志的一项只读指标，在约定时刻查一次。正常只记检查结果，缺数或查询失败在工作中心列为不同原因，用户可主动重查。异常走现有交付流程，明确本期不会自动追踪后续更正。仍需显式记录静默检查完成，省去跨时段复查和多次发布。暂时没有可信数据来源时，先完善历史和最近交付的展示。

**官方参照。** [Grafana](https://grafana.com/docs/grafana/latest/alerting/fundamentals/alert-rule-evaluation/nodata-and-error-states/)区分查询成功却无数据与查询失败。[Power BI](https://learn.microsoft.com/en-us/power-bi/create-reports/service-set-data-alerts)按刷新检查，数值不变时避免重复通知。[Apache Beam 第 8.4 节](https://beam.apache.org/documentation/programming-guide/#watermarks-and-late-data)区分事件时间和处理时间，允许限定接纳迟到数据的窗口。本项目可借鉴时间边界，无需引入流式引擎。

**证据范围。** 基线 `c10dac5`。MyBatis 3.5.17 加载项目 XML，H2 2.3.232 PostgreSQL 模式只建内存表。领取只取实际展开的候选查询，固定时钟并去掉锁子句。修订只将 MD5 换成 H2 同类函数。历史直接造行核对读法，未证明这些状态能由正常调度依次产生。游标试验直接调用 Mapper，页面及聊天接口的分页限制各自保留。Vue 函数以 TypeScript 解析后在内存执行，轮询使用模拟返回。六日策略单独模拟，未验证真实投递、数据库并发、模型、浏览器或业务数据。
