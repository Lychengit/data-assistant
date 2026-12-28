# 两份绩效表只取数值，能不能看出哪些医生下降

[第九轮总览](research-decisions.md) · [两期口径、出诊日和范围](research-comparison-periods.md) · [上次选项和取数](research-option-solutions.md) · [文件导入](research-sheet-reading.md)

**不能靠两次查询的行号配对。** 用户问“哪些医生下降”，必须知道两个数是不是同一人的，两个期间是否完整。即使两份表都恰好有三行、都没有截断、各自的总数也完全正确，还是可能算错名单。现有选列能正确返回所选字段。风险在后续拿这些字段做什么。

## 两份响应一模一样，正确答案有四种

用项目 [DoctorPerformanceApi.performance](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L53)、[实际 MyBatis 语句](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13) 和 [ResponseFields](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFields.java#L87) 做对照。数据固定为同一科室、同一个合成指标。前期 A、B、C 依次为 10、8、6。后期只改变 11、9、7 分别属于谁。每次分别查两个月。A 与 B 同名。

| 后期 A、B、C 的真实值 | 只取数值时看到的顺序 | 按医生编号比对的下降名单 |
|---|---|---|
| 11、9、7 | 11、9、7 | 无 |
| 11、7、9 | 11、9、7 | B |
| 9、11、7 | 11、9、7 | A |
| 9、7、11 | 11、9、7 | A、B |
| 7、11、9 | 11、9、7 | A |
| 7、9、11 | 11、9、7 | A |

分别运行 H2 1.4.200 和 2.3.232，六组输出均符合上表。试验固定请求编号，逐个比较仅取 `metric_value` 的整份后期 JSON，全部相等。在真实请求中即使请求编号各不相同，它也不能说明每一行属于谁。

以第五行为例，选取 `["doctor_id", "metric_value"]` 后，后期实际顺序为 B 11、C 9、A 7。按排名逐行相减得到 +1、+1、+1。按医生编号算得到 A −3、B +3、C +3。两者合计都是 +3。**用总数复算，查不出这次错配。**

## 为什么现有选列不会自动补出医生编号

1. [入参注解](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L106)将字段相对路径设为 `rows`，必返项只有 `httpPath`、`truncated`、`provenance`。编号、姓名、科室、月份、指标编码、数值均可单独选择。
2. [请求进入业务方法前](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFieldAdvice.java#L52)核对列名。[递归裁剪](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFields.java#L167)对数组逐项保留所选值，不会修改业务排序、去重或增加编号。两次请求分别按各自的指标值降序排列。
3. “同一个月排名前三位的数值”可以只要数值。“这三位医生下月的值”要保留第一期的人群并按键再取。即使两次都带编号，分别截取各期前两名仍会漏掉 A。实调第五组将行数上限调为 2，后期返回 B、C 和 `truncated=true`，A 在第三行。此时不能把 A 解释为后期零值。

### 对接口参数反馈意味着什么

| 本轮输入 | 选列代码行为 | 适合给 Agent 的处理 |
|---|---|---|
| `fields: []` 或 `["rows.doctor_id"]` | 抛出 `InvalidSelection`。字段名应相对 rows 填写 | 指明错误在 fields，给契约中的合法相对路径，沿用[已有选列错误处理](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFieldAdvice.java#L89) |
| `["metric_value", "metric_value"]` | 接受，投影后只有一列 | 重复选中同一字段不会得到两个时期，保留去重后的字段 |
| `["metric_value"]` | 合法，按要求返回 | 单纯看数值可使用。需要逐人关联时，由分析动作检查是否有可用的关联键 |
| `["doctor_id", "metric_value"]` 但已截断 | 合法，保留截断标记 | 可展示已返回行，不能据此统计未出现的人。继续授权取数或改由业务端执行两期分析 |

**建议把检查放在知道用途的入口。** 比如在用户点“按人比较”后，先验证两份数据是否同一统计粒度、同一业务范围、能否定位同一批次、有没有必需的键及完整数据。若能从原业务批次按权补齐，再继续计算。只能重新查询最新数据时，两期都重查并展示新的取数时间。不要让通用选列器分析用户话术，也不要把合法的单列请求当作参数错误。

## 只有医生编号也未必够

在第三个月构造 D 在 L 科室值为 12，在 K 科室有两条相同的 −2。负值用于通用绩效指标排序试验，不代表开方张数可以为负。

- [演示表](../../deploy/migrations/V3__doctor_domain_skeleton.sql#L8)允许这三行存在。实调 `doctor_id=D`、不传科室，返回三行。指定 K 仍有两行。只用编号，或把编号和科室拼起来，都不能证明同一月份每个键唯一。
- [名单 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L4)对编号、姓名、科室三列一起去重，实测 D 在名单出现两次。按编号升序时，两个测试版本一个先返回 K，一个先返回 L。不能用列表中第一条替用户选科室。
- 第三个月 K 科室另有 A 空值、B 2、C 0。H2 2.3.232 中仅调整 `DEFAULT_NULL_ORDERING`，上限为 2 时，HIGH 返回 A 空值和 B 2，LOW 返回 B 2 和 C 0。显式按 `CASE WHEN metric_value IS NULL THEN 1 ELSE 0 END, metric_value DESC, doctor_id` 排序，本例两次均为 B、C。若业务问最高两人，需决定空值是否参与，不能靠库默认顺序决定。排到末尾也不等于排除，实际有值的记录不足两条时尤其要区分。

[PostgreSQL 排序规则](https://www.postgresql.org/docs/current/queries-order.html)说明降序默认空值在前，[LIMIT 说明](https://www.postgresql.org/docs/current/queries-limit.html)要求可预测的子集有确定顺序。H2 对照用来说明条件差异。目标旧库并未实测。即使明确空值顺序，重复的医生键仍需先核实业务粒度。

## 收藏这次分析时，能否只看原结果还原查询条件

**不能。** 用上面的三位医生，分别提交两次一月查询，仅改变是否指定 K 科室。[接口入参](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L100)接受科室和医生筛选，[返回的口径信息](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L89)记录月份、指标、定义和请求编号，没有把这两个筛选条件作为独立字段返回。下表两列均选医生编号和指标值，测试时固定请求编号，排除标识本身造成的差异。

| 合成记录的变化 | 未指定科室 | 指定 K 科室 |
|---|---|---|
| 最初只有 K 科室 | A 10、B 8、C 6 | A 10、B 8、C 6。两次返回的整份 JSON 一样 |
| L 科室新增 D 12 | D 12、A 10、B 8、C 6 | A 10、B 8、C 6 |
| 只查 A，尚无 A 在 L 的记录 | A 10 | A 10。两次返回的整份 JSON 一样 |
| A 另有一条 L 科室的 12 | A 12、A 10 | A 10 |

即使首次展示全部科室列，也只能证明当时看到的行都在 K，不能知道用户是否指定 K。两版 H2 均复现。这里的未指定仅指演示查询，真实环境下仍由业务服务按本人当前资格过滤。

**当前可复用的线索。** [工具入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L122)将业务参数放入 `args`。[回放投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L215)也会带出工具调用输入。因此原轮次仍有望找回当时提交的筛选，但用户明确的条件、模型当时补的条件和业务服务实际应用的范围可能不同。只凭历史参数无法判断“今年一月”以后是每年一月，还是永远固定在该月。

**推荐的保存预览。** 让本人先看到“比较对象为 K 科室”或“比较对象为执行时获准的全部科室”，以及“固定一月”或“每次运行取上月”。模型结合原话整理，用户可修改。程序只保存经过授权和校验的业务筛选与期间规则，展示列另存。运行时重新核对当前接口、指标、权限和实际取数范围。原报告保留独立的可核对入口。若只有结果且无法证实筛选，先把它作为原结果查看，不自动生成一个声称条件完全相同的刷新入口。

## 对交互结果、常用分析和评测的建议

| 议题 | 统一做法 | 小范围做法 | 推荐与验收 |
|---|---|---|---|
| 02 交互结果 | 业务端定义可执行动作。按人比较由服务端处理真实键、授权和完整性，展示列由用户选择。详情沿原批次重验权限 | 保留聊天内表格和选列。缺键、截断、重复时说明只能看当前行，提供重新查询入口 | 先做按人比较这个明确动作。隐藏编号后仍要正确识别 A，无法定位时不生成缺席或停开名单 |
| 04 常用分析 | 保存期间规则、先选人还是先排名、并列处理和口径。展示列独立保存，运行时重新推导权限 | 先保存个人技能步骤和问法，逐次回显实际条件。不承诺复现原批次 | 先支持保存步骤。要生成固定名单时，要求“上月前二本月怎样”查 A、B，“本月前二是谁”查 B、C |
| 补充 接口参数反馈 | 业务分析动作返回缺少的键、是否截断、可否同批补读等明确信息。通用契约只检查已声明的字段 | 保留现有字段错误提示，为比较动作补明细不完整提示 | 复用已有选列。空字段列表应可修正，合法的数值列单查仍成功，跨表缺键不能随意连接 |
| 13 业务评测 | 用同一批数据分别验证人数、具体成员、方向、差额、未匹配原因和原始来源 | 先人工核对上表六组，再加入截断及重复两组 | 首先采用小样本。始终回答“无人下降”会命中 1 组，只报总差额 +3 会命中所有总量题，却没有回答逐人问题 |

**成本与边界。** 如果只要求显示一份表，不必建设通用分析平台。业务端直接返回两期比较结果，能保留现有接口自动扫描、角色授权和固定 SQL。若多种业务都要在同一结果上连续比较，才值得增加统一的比较动作契约。结果字段白名单只控制显示内容，不能充当数据权限。

**复核条件。** 基线 `c10dac5`，JDK 21、MyBatis 3.5.17，H2 两个版本均为 PostgreSQL 模式。使用合成表和固定字典替身，加载项目实际 [JdbcDoctorQueryExecutor](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutor.java#L24)、业务方法、输出契约及选列方法。Jackson 裁剪沿用项目的小数位设置。未经过完整 HTTP、网关或真实模型，按行相减是对照算法，未证明现有 Agent 在真实请求里采用过该算法。
