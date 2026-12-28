# 保存“上个月”后，每次到底查哪几天

[第十轮总览](research-counterexamples.md) · [初版两期分析](data-analysis-design.md#agent-如何表达问题) · [嵌套参数](research-analysis-contracts.md#接入选择) · [定时执行的日期来源](research-schedule-time.md)

**建议对外日期写清首日和末日都算，内部统一换成下一个业务日的起点。** 比如用户说“查六月”，界面显示 6 月 1 日至 6 月 30 日，固定 MyBatis 的范围用 6 月 1 日零点起、7 月 1 日零点止，排除后者。每次保存和执行都回显具体期间。这里核对的是候选分析接口，现有[医生绩效接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L96)只收月份。

## 两份设计稿的结束日不是同一个含义

[最初的示例](data-analysis-design.md#agent-如何表达问题)把第二季度写成 4 月 1 日至 6 月 30 日，正文明确包含结束日。[后来的两月示例](research-analysis-contracts.md#接入选择)把八月写成 8 月 1 日至 9 月 1 日，九月又从 9 月 1 日开始，原文没有在参数名上说明结束日是否计算。如果都算末日，9 月 1 日会进两期。若都排除末日，第一份示例会漏掉 6 月 30 日。属于设计稿歧义，未发现已部署两个相互冲突的分析接口。

**单日对照。** 内存表使用 `TIMESTAMP(6)`，保留微秒。除前一天末尾和次日零点，还放入当天零点、11 时、23:59:59.999000、23:59:59.999001 和 23:59:59.999999 共五行。两个版本的 H2 用 MyBatis 绑定相同时间值，均从当天零点起查询。

| 结束条件 | 读到的行数 | 发生了什么 |
|---|---:|---|
| 小于当天零点 | 0 | 整天漏掉 |
| 小于等于当天零点 | 1 | 只有第一行 |
| 小于等于当天 23:59:59.999 | 3 | 最后两行被漏掉 |
| 小于等于次日零点 | 6 | 次日第一行被重复计入 |
| 小于次日零点 | 5 | 当天五行完整，次日不进入 |

建议在 DTO 用 `startDate` 与 `endDateInclusive`，说明日期按业务日计算。内部复用 [BusinessTime.DateRange](../../common/platform/src/main/java/com/djzy/assistant/common/time/BusinessTime.java#L76) 的 `start` 和 `endExclusive`，只在业务服务转换一次。另一个可行选择是外部直接用 `endExclusive`，由业务界面或调用方显式转换。它适合已有同一约定的程序接口，聊天场景更易出现模型多加或少加一天。两者只选一种，不并行支持两套参数。

## 保存的是一月还是每次运行的上月

[聊天提示](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java#L44)按本轮基准日期生成日历信息。[定时执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L923)传当期计划时间和时区。业务数据按哪一时区统计仍由业务服务决定。普通定时任务继续按话术执行。如果用户选择保存严格复算的分析，建议另存期间规则或明确固定日期，并回显当期实际使用的区间。

| 本次意图 | 基准日或操作 | 试验结果与选择 |
|---|---|---|
| 最近七天，包含今天 | 2026-09-01 | 项目 `recentDaysOf` 得到 8 月 26 日到 9 月 2 日之前。9 月 1 日可能仍未报齐 |
| 前七个完整自然日，不含今天 | 同一天，以前一天为最后一天调用 | 8 月 25 日至 9 月 1 日之前。与前一问只差一天，但不能承诺上游已报齐 |
| 上上个月最后一天 | 2024-03-31 | 连续减一个月得到 2 月 29 日，再减一个月得到 1 月 29 日。按月份定位再取月末得到 1 月 31 日 |
| 每个月都从一号到下个月一号 | 2000 至 2399 共 4,800 个月 | 按月份重新构造的区间天数全部与该月天数一致 |

另从每个月最后一天出发，连续两次 `minusMonths(1)` 和“目标月最后一天”有 2,800 组日期不同。其中包括当前月本来就比目标月短的情形。这里比较两种规则，没有把 Java 合法的日期调整当成运行错误。项目已有 [previousMonthOf](../../common/platform/src/main/java/com/djzy/assistant/common/time/BusinessTime.java#L47)，应复用 `YearMonth` 定位目标月，再确定两端。

**按自然日加一天。** 上海在本次四个日期里都是 24 小时。纽约 2026 年 3 月 8 日有 23 小时，11 月 1 日有 25 小时。以当天零点固定加 24 小时，分别得到次日 01:00 和当天 23:00。当前 [BusinessTime](../../common/platform/src/main/java/com/djzy/assistant/common/time/BusinessTime.java#L23) 固定上海，本例说明跨时区扩展时应将两端分别转为该业务时区日界。不要把收报告所在地当作医院所在地。

## 字段格式正确仍需哪些检查

将两个带 `@NotBlank` 和四位年、两位月、两位日格式约束的字符串放入样本 record。实调[项目扫描器](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L122)得到必填字段和字符串模式，未表达某年二月有几天。在 JDK 21 对照如下。

| 入参 | 满足字符格式 | 默认 `ofPattern("yyyy-MM-dd")` | `LocalDate.parse` |
|---|---|---|---|
| 2024-02-29 | 是 | 原日期 | 原日期 |
| 2026-02-29、2026-02-31 | 是 | 均改成 2 月 28 日 | 拒绝 |
| 2026-04-31 | 是 | 改成 4 月 30 日 | 拒绝 |
| 2026-19-01 | 是 | 拒绝 | 拒绝 |
| 0000-01-01 | 是 | 拒绝 | 接受。仍需核对业务允许年份与目标库范围 |

还实调 [recentDaysOf](../../common/platform/src/main/java/com/djzy/assistant/common/time/BusinessTime.java#L62)，传 −1、0、1 时都得到一天。直接构造同日起止的内部 `DateRange` 会拒绝。当前提示使用固定 7 天，没有确认模型可以向此方法提交负数。新接口若允许填写 N，应在业务入口拒绝非正值，不能把内部兜底作为用户输入规则。外部首末日相等代表一天，先将含末日转换成排他结束日期再创建内部区间。

**怎样告知模型。** [医生服务对 DTO 校验失败](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/ApiErrorHandler.java#L48)给通用请求错误，[Agent 的业务错误识别](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L373)只对特定错误提取可纠正提示。因此单给新接口添加一个错误码还不足以闭合反馈。建议从真实参数路径和业务校验生成可公开的说明，例如下例仅为拟议结果。

```json
{
  "code": "INVALID_DATE",
  "field": "prior.endDateInclusive",
  "message": "2026 年 2 月没有 29 日。请核对前期结束日期。"
}
```

用户明确要求“完整二月”时，按月规则重新计算即可。用户明确写出了不存在的某一天且无法确定本意时再澄清。不能因日历错误删掉时间条件，也不将无权限、签名失败、内部异常归入参数错误。

## 怎么选

**统一做法。** 04 固定分析保存业务时间规则、期间对象和范围，按每次执行的基准日展开。补充议题在契约中声明日期含义，业务服务严格校验日历、可用范围和比较关系，网关与 Agent 传递可公开的字段问题。业务端只向固定 SQL 绑定已转换的时间边界，返回实际期间、数据截至和是否已报齐。跨期条件取决于问法，独立区间允许重叠，“随后是否再开”需核查先后。

**小范围做法。** 先限定自然月，用项目现有月份规则，固定示例和回显月份。无需向模型开放任意天数。只能按月提供的数据继续按月回答。若需任意起止日，小范围方案不够，应采用统一做法。

**推荐。** 保持现有月度接口简洁。逐医生跨期分析若要覆盖任意期间，采用对外包含末日、内部排除次日的单一约定。先复核五个边界时间、无效日期、闰年、跨月补跑、未报齐日，再测真实业务库时间列和 JDBC 时区。最初的原始需求与各轮示例保留，附加本次说明。

**来源与限制。** [JDK 21 日期解析器](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/format/DateTimeFormatter.html)、[SMART 和 STRICT](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/format/ResolverStyle.html)、[LocalDate](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/LocalDate.html)、[YearMonth](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/YearMonth.html)。基线 `c10dac5`。H2 1.4.200、2.3.232，MyBatis 3.5.17，内存表中的时间为同一当地时区的示例，Java 时区试验独立进行。未连接真实数据库、执行调度或调用模型。
