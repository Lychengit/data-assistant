# 一分钱在哪里丢了，转存之后能不能找回来

[返回本轮总览](research-design-checks.md) · [上轮数字对照](research-query-options.md#差一分的两条记录能否区分) · [原生续读与迭代成本](research-analysis-context.md#一轮连续读取的实际代价) · [统计与数字校验](research-analysis.md#03-数字校验)

**一分钱在 Agent 首次把网关正文读成通用 Map 时丢失。** 之后把长结果完整保存再读回来，拿到的仍是已经变化的值。本轮把十进制读取作为试验变量，继续经过项目工具适配、原生转存和分段读取。结果支持先调整业务响应的读取方式，无需为修正这处精度修改 AgentScope。

## 三种长度都核对到最后一位

两条合成记录的金额是 `1234567890123456.79` 与 `1234567890123456.78`。模拟网关响应另有嵌套明细、负数、指数、零、空值、长整数、文本编号 003 和业务截断标记。下面以工具正文中的两个值按十进制相减。试验程序负责比较，未让模型做减法。

| 工具正文长度 | 实际经过的步骤 | 现行读法的差额 | 试验读法的差额 |
|---:|---|---:|---:|
| 404 | 直接读取工具结果 | 0.0 | 0.01 |
| 26,585 | 项目展开 JSON，大结果中间件仍给全文 | 0.0 | 0.01 |
| 81,585 | 原生转存后按每段 4,000 个码点读取，共 21 段 | 0.0 | 0.01 |

- [工具读取网关响应](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L347)使用[默认 ObjectMapper](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L53)把 JSON 读入[非定型 Map](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L586)。试验仅在另一个内存实例上启用 [Jackson 2.18.2 的 USE_BIG_DECIMAL_FOR_FLOATS](https://javadoc.io/static/com.fasterxml.jackson.core/jackson-databind/2.18.2/com/fasterxml/jackson/databind/DeserializationFeature.html#USE_BIG_DECIMAL_FOR_FLOATS)。结构化结果中金额类型从 Double 变成 BigDecimal。
- [过滤内部路由字段并生成工具正文](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L506)后，嵌套金额仍为 `1234567890123456.78`，`-0.10`、`0.00`、`0.3100` 的小数位保留，`1.2300e-7` 序列化为 `1.2300E-7`。这保证该样本的数值与精度，不能保证每个输入字符都原样不变。两种读法都保留了文本编号、空值和截断提示，合成内部路径未出现在工具正文。
- 调用[实际工具结果转换](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L198)、原生中间件和[项目 read_file](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java#L34)。两份长结果分别拼回了各自转存前的工具正文，逐字相同。初始输入与转存正文间仍有过滤及重新序列化。这里直接循环读取，未走 10 次工具迭代的真实问答。

## 同一批数据为什么有时进模型有时转存

三个数字由三个地方决定，分别用隔离样本验证。

| 判断 | 决定点 | 本轮结果 |
|---|---|---|
| 业务端最多给多少行 | [医生配置](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/config/DoctorInterfaceProperties.java#L31)、[固定 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13)和[绩效查询](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L60) | 查 5,000 行时全部返回，`truncated=false`。查 5,001 行时只返回 5,000 行，`truncated=true`。续读无法取到未返回的第 5,001 行 |
| 工具文本怎么排版 | [GatewayToolPlane](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L541) | 紧凑正文超过 24,000 个 Java 字符后，工具改为缩进换行。实际文本会变长，所有行仍在 |
| 模型先收到多少 | [项目共享转存开关](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L285)和 [AgentScope 2.1.0-beta2 源码包](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.1.0-beta2/) | 开启共享存储时，普通测试工具的 79,999、80,000 字符均直接通过。80,001 触发转存，模型入口收到路径和首尾预览。本机该样本共 4,330 字符，路径长度会影响总长 |

框架的 `ToolResultEvictionConfig.java` 第 48、51 行给出 80,000 和首尾各 2,000 的默认值。`ToolResultEvictionMiddleware.java` 第 255、295 至 307 行使用字符串长度判断、生成预览。这里采用对应版本发布包，已对照本机依赖与 Maven Central 上该版本的 SHA-1。转存长度为 Java UTF-16 代码单元，续读位置为 Unicode 码点，中文、表情、换行及数值书写都会影响长度。**字符数不能直接当作 Token、网络字节或固定行数。**

### 医生接口的 40 组对照

使用真实绩效接口、选列、MyBatis 查询和内存合成表。10 个数据规模为 20、250、450、500、800、1,000、1,200、2,000、5,000、5,001。每个规模对比默认六列与只选编号和数值两列，再各跑现行读法及试验读法。前两位用上述金额，其余为 `100.00`。固定长度编号与姓名，按金额降序、编号升序排列。表列部分样本，数字均为本机正文长度。

| 表内行数 | 列 | 现行工具正文 | 十进制工具正文 | 十进制读法下，原生中间件给下一步的正文 | 业务是否截断 |
|---:|---:|---:|---:|---|---|
| 250 | 6 | 46,911 | 47,155 | 全文 | 否 |
| 450 | 2 | 20,558 | 21,002 | 全文 | 否 |
| 450 | 6 | 84,111 | 84,555 | 4,330，预览 | 否 |
| 1,200 | 2 | 79,611 | 80,805 | 4,330，预览。现行读法给全文 | 否 |
| 5,000 | 6 | 930,411 | 935,405 | 4,331，预览 | 否 |
| 5,001 | 6 | 930,478 | 935,472 | 4,331，预览，包含业务截断提示 | 是 |

现行读法 20 组中有 11 组转存，试验读法 20 组中有 12 组转存。两种读法的前两笔差额在各自 20 组完整工具正文中分别都是 0 和 0.01。1,200 行、两列这个样本刚好跨界，保留 `100.00` 末尾的零也会增加长度。不能把预览变化误判成精度修复丢了数据。

### 取消缩进会更省吗

用上述试验读法，取 250、450、1,200、2,000、5,001 五个规模，分别用两列和六列，对比三种格式。30 份 JSON 经十进制读取后与对应原结果结构相等。第三种在内存中将其余属性和 rows 开头放第一行，随后每个数组元素单占一行，保留外层 JSON 对象。

| 样本 | 现有排版 | 全部紧凑 | 每条记录一行 |
|---|---|---|---|
| 450 行六列 | 84,555，转存，预览 4,330 | 60,602，全文 | 61,053，全文 |
| 1,200 行两列 | 80,805，转存，预览 4,330 | 55,502，全文 | 56,703，全文 |
| 表内 5,001 行六列，已返回 5,000 行 | 935,472，转存 | 670,363，转存 | 675,364，转存 |

最后一组在相同转存路径规则下分别调用 `read_file(offset=2500, limit=1)`。现有缩进和紧凑格式都未命中编号 D002500，第三种格式返回 134 个字符且包含该编号。该样本已知第 2,500 行的编号，**任意医生编号不等于行号**。行偏移只是取文本的便捷方式，不能替代筛选、排序和业务查询。

**选择建议**　不能只以序列化长度判断节省。450 行六列改成紧凑后，下一步可能收到 60,602 个字符，远多于原来的 4,330 个预览字符。若主要查总数、变化率或前十，优先让业务端提供完整统计和少量明细，按条件继续下钻。确有“按已知行段取一批”的需求，再考虑对明确的表格类型采用每条一行。对任意嵌套结果保持通用读法，避免新增按业务接口名选择格式的分支。

## 工作区写不进去时，模型收到什么

**模拟持久写入失败时，第二次模型调用收到了完整的 81,013 字符。** 正常写入时，同样的工具只给路径和预览。80,000 是原生尝试转存的判断值，不能用它保证每次送模型的最大长度。

先单独对原生中间件注入两种失败，分别让文件系统返回写失败和抛异常，下一步收到的都是全文。再参照[仓库的共享工作区用例](../../agent-service/runtime/runtime-agentscope/src/test/java/com/djzy/assistant/runtime/agentscope/SharedAgentTest.java#L81)，真实运行 [AgentscopeRuntimeAdapter](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L256) 的创建会话和轮次执行。使用独立的只读合成工具 `iface_ping`，只返回一条长文本。替身模型声明 256,000 上下文窗口，第一次请求工具，第二次收集工具输出并返回固定答案。测试标记放在正中间，首尾预览覆盖不到。

| 内存工作区条件 | 本轮观测到的写入尝试 | 第二次 Model.stream 中的工具文本 | 两种请求格式化后能否找到中部标记 |
|---|---:|---|---|
| 正常 | 1 | 4,306 字符，含转存路径 | 都没有 |
| 仅第一次写入抛异常 | 2 | 4,306 字符，含转存路径 | 都没有 |
| 每次写入都抛异常 | 2 | 81,013 字符，和原工具输出逐字相同，无转存路径 | 都能找到 |
| 未装配存储 | 0 | 81,013 字符，无转存路径 | 都能找到 |

四组均有两次模拟模型调用和轮次结束事件。另将收到的消息分别送入 [DeepSeekFormatter 与 OpenAIChatFormatter](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-model-openai/2.1.0-beta2/)，仅在内存格式化，未发出供应商请求。4,306 与上表 4,330 的差别涉及实验用的工具标识和路径长度。这里测量工具输出块，不含系统提示、工具定义和其他上下文。

**为什么观察到两次写入**　发布包中 `ToolResultEvictionMiddleware.java` 第 123 至 138 行在同一次准备过程中依次处理历史和当前输入。第 214 至 220 行成功取得替换内容后才能复用。第 259 至 288 行写入失败或抛异常时记录警告并返回空替换结果。两个位置都出现的工具块在首次失败后可能再次尝试。不能据此把“两次尝试”当作承诺的重试次数，也不能认为所有故障都会放行全文。实际共享库失联还可能在保存轮次、身份或消息时提前终止，本试验只让工作区写入失败。

### 对现有项目的建议

- **统一方案**　在[模型创建与接入](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L88)处复用统一的发送前检查，在原生转存、压缩和历史装配之后，检查实际即将交给模型的工具块和本轮上下文预算。对已超出允许范围且没有可读引用的结果，中止此次过大的模型请求并留下明确原因。小结果、正常预览、合理的分段读取继续使用原生能力。对长文和嵌套块核算时要覆盖全部输出块，避免只数第一段或把重复元数据当作供应商输入。代价是要验证流式、确认续跑、定时执行和各适配器，模型调用前能否准确估算 Token 还需按供应商能力验证。
- **小范围方案**　先在高频分析接口中由业务端返回准确的总量、分组和必要的首屏，明细用筛选或稳定批次分页。保留原有完整原文、来源与可授权续查的引用，不能恢复时明确说明。先为已有转存失败和大输入增加不记录正文的计数。能降低这些接口的风险，无法保证其他技能脚本和历史工具结果不把长文本交给模型。
- **选择条件**　若对每次模型请求有硬性成本或数据外发要求，应选统一方案并实测失败分支。若只是先做医生分析，可从小范围做法开始。两条路径都要保留已经完成的业务操作结果。存储异常时禁止为重新取得结果而自动重做有副作用的调用。业务数据是否允许送模型仍由授权和业务规则决定，转存不能替代该判断。

## 网页端只换算成分够不够

当前聊天结果和未来结构化表格要分开考虑。用项目[网页 HTTP 读取](../../web/src/api/http.ts#L108)、合成响应及 Node.js 22.13.1 单独比较。这里检验可选的数据交换方式，未开发分析卡片。

| 送入网页的值或读取方式 | 观察到的结果 |
|---|---|
| 两个金额按 JSON 数字传入 | 都变成 `1234567890123456.8`。首次解析后再转字符串也一样 |
| 用分表示较小金额，传整数 12345679 和 12345678 | 仍能区分 |
| 用分表示本次大额样本，传整数 123456789012345679 和 123456789012345678 | 两个都变成 123456789012345680。另测长整数 9007199254740993，读到 9007199254740992 |
| 精确数值作为文本交给原有 request | 两个金额、长整数、`0.3100` 与 `1.2300e-7` 均保留，截断标记仍是布尔值 |
| 通过 requestBlob 取得原始文本，首次解析时使用 [JSON.parse 的 context.source](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/JSON/parse) 取数字原文 | 这组样本同样保留。但需要控制首次解析且运行环境支持，无法恢复前面已被改写的值 |

[安全整数范围](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/Number/MAX_SAFE_INTEGER)需要按单位换算后的最大值核对。如果用文本，按默认字符串排序得到 10.00、100.00、9.50。**推荐**由业务端按十进制比较和聚合，结构化表格只对要求保真的字段声明精确文本、单位和小数位，排序由业务侧或可靠的十进制比较器完成。不要把所有数字一律字符串化。小改可以只修 Java 的首次读取，暂不承诺网页参与金额复算。

## 本轮依据和边界

- 基线 `c10dac5`。JDK 21.0.2 将工具面、工具适配器、读取器、医生接口、契约和仓库等 11 份源码在内存重编译，25 个类与本机加载版本逐字节一致。3 份相关 MyBatis 映射与源码一致。H2 2.3.232、MyBatis 3.5.17、Jackson 2.18.2。合成事实列使用 `DECIMAL(18,2)`。
- 医生接口试验用 MockMvc 经过实际 DTO、选列、口径查询和 SQL。网关客户端替身把对应原始响应交给 `GatewayToolPlane.invokerFor`。其后调用真正的结果块转换、中间件及内存存储。没有运行完整网关签名、真实登录或医生行权限。三种排版仅在试验中生成，未改变服务配置。工具正文精度仅能证明送出前保真，不能保证模型最终措辞、推理或计算正确。
- 工作区故障样本是另一组独立调用，状态、原生日志与共享存储在内存，独立临时目录由 SDK 建立工作区索引。未连接项目数据库、Redis、对象存储、浏览器或模型供应商。未测真实 Token 用量、跨机写入、服务整体停机或并发性能。
