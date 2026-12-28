# 算式复算通过，能给整句回答标“已核对”吗

[返回本轮总览](research-workflows.md) · [此前的符号和指标错配试验](research-analysis.md#03-数字校验) · [金额在工具链的传递](research-result-fidelity.md#三种长度都核对到最后一位) · [覆盖率示例](research-rate-comparison.md)

**目前只能据此说明若干数字和算式通过了组件的检查。** 本次把算式固定为 `73 次 − 27 次 = 46 次`，只把回答中的 46 改成 4600，组件也通过。决定结果的是文字扫描时把每个算式的数值和它的 100 倍一起加入了允许集合，计数也走了这条路径。

本轮直接调用 [LedgerValidator](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/LedgerValidator.java#L33) 和 [ExpressionVerifier](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionVerifier.java#L31)。按[当前接入说明](../../README.md#L341)和[未完成项](../../README.md#L448)，尚未用这套组件校验最终聊天答案。以下定位的是接入前的风险，不能据此推断真实用户收到过这类回答。

## 同一算式，只改一句话

使用 `LedgerValidator(2, Set.of())`。登记 A1 为 73 次、A2 为 27 次。表达式的结果和展示数字都填 46，正文模板为 `change {待测值}次`。表中列出实际传入的待测部分。数值、展示、单位及引用分别变化，未说明的条件保持原样。

| 改了哪一项 | 实际结果 | 这次检查说明什么 |
|---|---|---|
| 正文填 46、+46、−46（试验用 ASCII 正负号） | 全部 PASS | 数字可匹配，方向并未绑定 |
| 正文填 47、460、4601 | 全部 DEGRADED，未覆盖数字 | 组件确实检查了正文 |
| 正文填 4600、4600% | 全部 PASS | 加入了 46 的 100 倍，未要求表达式是比例 |
| 两项都为次，把声明单位和正文改成元 | PASS | 数量不能直接变成金额 |
| A1 改为 73 元，A2 仍为 27 次，声明 46 元 | PASS | 减法没有拒绝不同类型的输入 |
| 只把表达式另列的 `refs` 改成 `["A9"]` | PASS | 复算仍读取算式中的 A1、A2，单独列出的来源可能不实 |
| 外层 `figureRefs` 改成 A9，或把算式改成 `A1-A9` | 各自 DEGRADED | 外层编号检查、算式解析都会发现这两种错误 |

[正文扫描](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/NumberAssertionScanner.java#L69)取绝对值后加入结果与放大 100 倍的数字，[匹配方法](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/NumberAssertionScanner.java#L89)还对百分号做换算。它没有判断“46 是哪一项、哪个期间、什么单位”。[表达式复算](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionVerifier.java#L52)按引用推算结果单位，[公共单位选择](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionVerifier.java#L124)遇到维度冲突仍返回首个维度的基础单位，[计数转换](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/UnitConverter.java#L85)直接返回所传的数值。这解释了两种单位误判。各例仅证明对应方向和输入组合，不代表任意错误单位都能通过。

## 比例、百分点与相对变化

另将 A1 和 A2 设为 73% 和 27%。业务上由 27% 到 73% 可说“上升 46 个百分点”或“相对增长约 170.37%”。两者的分母和表达含义不同。

| 算式 | 声明数值、单位及展示 | 实测 |
|---|---|---|
| `PP(A1,A2)` | 46，百分点，显示 46 百分点 | DEGRADED，`EXPRESSION_UNIT_MISMATCH` |
| `PP(A1,A2)` | 46，ratio，显示 4600% | PASS，错误的展示也能通过 |
| `DIFF(A1,A2)` | 0.46，ratio，显示 46%，正文写 46 百分点 | PASS，文字和展示采用不同说法 |
| `MOM(A1,A2)` | 1.7037，ratio，显示 170.37% | PASS，与本例相对变化吻合 |

[PP 计算](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionParser.java#L212)已把两个小数比例的差乘 100。[单位表](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/UnitConverter.java#L25)认识比例和百分号，缺少百分点。[结果单位推导](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionVerifier.java#L124)仍沿用输入的比例维度，后续显示若再乘 100 就多放大了一次。建议由运算类型明确输出单位，`PP` 输出百分点，相对变化输出比例。分母未知或为零时不给相对变化值。本例无关药占比存储倍率，原值返回规则不变。

## 两笔相差一分钱，何时会被算成零

直接传入从十进制字符串构造的两个 `BigDecimal`，单位都是元，整数部分相同，尾数分别为 .79 和 .78。两次分别声明差额 0.01 和 0，观察复算。这里绕过了网页、JSON 与工具传输。

| 第一笔示例 | 单位归一后两笔数 | 声明差 0.01 元 | 声明差 0 元 |
|---|---|---|---|
| 123456789012.79 至 12345678901234.79，整数 12、13、14 位的三组 | 每组仍差一分 | 通过 | 拒绝 |
| 123456789012345.79 | 均变为 123456789012345.8 | 拒绝 | 通过 |
| 1234567890123456.79 | 均变为 1234567890123457 | 拒绝 | 通过 |

[取台账原值并归一](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/ExpressionVerifier.java#L114)时，即使元换元也会[乘以 1 并套用精度](../../common/platform/src/main/java/com/djzy/assistant/common/ledger/UnitConverter.java#L92)。这里的 16 是**有效数字总位数**，整数位也会占用。两笔相减前已经舍入成同一个数，最后再保留两位小数无法找回那一分。算式运算本身也使用有限精度。这个复现独立于上轮的金额传输试验。实际业务需要支持到多少位还要核对源字段和累计范围。参照 [JDK 21 BigDecimal 的精度与舍入](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/math/BigDecimal.html)。

## 推荐把核对结果限定到具体结论

**统一做法。** 业务接口提供有来源的指标、期间、范围、单位、原值和齐备情况。程序根据允许的运算类型和实际引用生成结果、单位、方向与展示文字。模型选择要比较的量并解释业务含义。聊天、分析表和定时报告共用同一条可回查的结果。普通说明可保留数字扫描作为提示，只有与具体证据绑定的结论才显示已核对。

1. 从实际引用推导来源，去掉需要模型重复手填的来源列表，或在保留时检查完全一致。运算前拒绝不兼容的单位、错误指标和不可比范围。人数、张数、次数均为数值，业务上仍不可互减。
2. 同单位保留原值，十进制倍数换算、加减和可精确完成的乘法保留精度。非整除比率按业务定义选取精度。筛选与并列判断尽可能直接比较原始分子分母，展示时再按规定舍入。
3. 若数值不完整、仅查到一页或口径冲突，展示可验证的部分和限制。用户纠错时区分“选错了数”“计算错误”“说错了单位”和“后来补报”，保留修正前后的来源。不要靠第二次模型调用证明第一次计算正确。

**小范围做法。** 先让医生服务产出一条完整的两期比较结果，页面展示两期值、差额、相对变化和对应来源，复用现有工具与动态返回字段机制。仅为这些程序输出的数字提供核对说明。普通聊天继续保留原有体验。成本较低，其他接口和任意自由算式暂时没有同等保证。

**取舍。** 若首个需求仍是医生两期比较，建议小范围先行，明确展示范围。若多个业务和日报都要共享“已核对”，再统一类型和运算规则。仅把现有校验器接到聊天末尾，两类需求都不能完整满足。

## 怎么复核

本地对 12 份 Java 源码做内存编译，13 个类与实际加载字节一致。先核过金额计算，再带非空正文复核上述误判，未接远程模型。后续验证优先逐项改变符号、单位、倍率、引用、期间、分母和金额尾数，确保错误样本被阻止、正确的百分点和一分钱被保留。再分别查聊天、历史和报告是否一致。模型评测单独判断是否选对业务量，不把确定性计算错误计成模型能力差异。
