# 第二轮调研记录 · 从模型选参数到医生查询返回

[返回总览](product-research.md) · [统计与数字校验](research-analysis.md) · [交互结果](research-results-files.md) · [接口原始设计](agent-interface-contract-audit.md)

本轮追踪一个问题。“查 8 月门诊量，只要医生编号和数值。”先让平台把可用指标和参数交给模型，再检查实际查询后工具究竟返回了什么。基线为 `c10dac5`。下文是本机隔离调用结果，所用账号、科室、金额、字典和医生全部为合成数据。

## 实际调用了哪些部分

| 环节 | 本机执行内容 | 未覆盖的部分 |
|---|---|---|
| 运行时和工具 | 实际创建 [AgentScope 适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L99)，向 `callAsync` 传入工具名、结构化参数及本轮回调。读取返回的 `ToolResultBlock` 正文、状态和元数据 | 程序代替模型给出选项与调用次序。未发起模型推理，未走记忆、上下文压缩、聊天展示及后台轮次 |
| Agent 到网关 | [GatewayToolPlane](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L67) 与 [GatewayClient](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayClient.java#L43) 通过本机回环 HTTP 发送请求，调用网关真实目录、详情和业务控制器 | 临时 HTTP 入口将 JSON 交给控制器，测试身份固定，技能目录默认返回空列表。未运行登录、签名过滤器、完整应用或真实服务注册 |
| 网关到业务 | 实际调用 [AuthorizedInterfaceCatalog](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L162)、[权限判定](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L96)、[GatewayDataController](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L86)、[目录客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L49)和[业务客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java#L64)，再次经本机 HTTP 转交给 Spring MockMvc | 角色、注册项、配额由内存提供。只执行读接口。未验证 Redis、真实组织权限、分布式执行、服务签名及审计落库 |
| 医生服务 | 从实际 [Spring 方法与 DTO](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L53)扫描元数据，执行参数校验、[自动选列](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFieldAdvice.java#L52)、字典与绩效 MyBatis XML。医生端设置与配置一致的[未知属性拒绝](../../interface-doctor/src/main/resources/application.yml#L15) | JDK 21、H2 2.3.232 内存数据库的 PostgreSQL 模式，创建最少的三张测试表。未连接项目 PostgreSQL 或医院库，未装配业务审计切面 |

HTTP 入口仅监听本机临时端口，试验完成后关闭。依赖按本机测试类路径核对，主要版本为 AgentScope Java 2.1.0-beta2、Spring Web MVC 6.2.1、MyBatis 3.5.17 和 Jackson Databind 2.18.2。没有保存测试库、凭据或试验程序。以下每个“模型收到”均指工具将供模型读取的内容，无法据此断定真实模型如何取舍，也无法认定某次用户聊天发生过同样的现象。

## 一次查契约和指标候选，随后取业务数据

### 第一步 · 准备目录

本次仅授予 `doctor.performance`。实测 Agent 先读取 `/v1/permission/catalog`，网关读取医生服务 `endpoint-summaries`。随后 Agent 读取 `/v1/permission/skill-definitions`。返回的两个工具是 `interface_details` 和 `call_interface`。前者的工具说明已列出 `doctor.performance` 可以查 `metric_key`。没有将全部指标预先装进每轮上下文。

### 第二步 · 从“门诊量”查到指标编码

向 `interface_details` 提交以下输入。

```json
{
  "endpointCode": "doctor.performance",
  "options": { "field": "metric_key", "query": "门诊量" }
}
```

本次工具调用返回的关键字段如下，省略了其余说明和完整列定义。别名、单位和定义均来自合成字典。

```json
{
  "endpointCode": "doctor.performance",
  "paramSchema": { "required": ["month", "metric_key"] },
  "optionFields": ["metric_key"],
  "options": {
    "items": [{
      "metric_key": "outpatient_visits",
      "name": "门诊人次",
      "unit": "人次",
      "basis": "按接诊记录",
      "definition": "门诊接诊人次",
      "time_basis": "按接诊日",
      "aliases": ["门诊量"]
    }],
    "complete": true,
    "scope": "matching"
  }
}
```

**模型使用一次工具，内部有多次 HTTP 请求。** 首次观察到 Agent 调用网关 `endpoint/resolve`，网关分别读取医生服务的 `endpoint-details/doctor.performance` 与 `field-options`。随后同一进程再次查候选时，仅观察到 `endpoint/resolve` 和 `field-options`。[网关缓存契约 30 秒](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L33)，动态候选仍逐次获取。模型无需再用一次工具单独读参数结构。取真实业务值还要走下一步。

### 第三步 · 用受支持的参数查询

向 `call_interface` 提交以下输入。

```json
{
  "endpointCode": "doctor.performance",
  "args": {
    "month": "2026-08",
    "metric_key": "outpatient_visits",
    "fields": ["doctor_id", "metric_value"]
  }
}
```

实测观察到 `/v1/gateway/endpoint-call` 与 `/doctor/performance`。前一步的元数据版本未传给模型，[Agent 在本轮内保存](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L352)并自动放入本次请求的 `expectedMetadataVersion`。[网关](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L180)核对当前授权和已传版本。[业务查询](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13)读单月、单指标，再按数值降序及医生编号排序。实际响应片段如下，来源仅摘录口径相关字段。

```json
{
  "rows": [
    { "doctor_id": "d1", "metric_value": 30.0 },
    { "doctor_id": "d2", "metric_value": 20.0 }
  ],
  "truncated": true,
  "provenance": { "month": "2026-08", "metricKey": "outpatient_visits", "unit": "人次" },
  "endpointCode": "doctor.performance",
  "resultCoverage": "业务响应只包含本次返回的数据。如需更多，请缩小查询范围或使用接口明确提供的续查方式。"
}
```

试验将上限主动设为 2，[Java 配置默认值](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/config/DoctorInterfaceProperties.java)为 5000，实际部署值可调整。8 月三条明细为 30、20、10，7 月另有一条 51。**当前两条相加为 50，8 月全量是 60。** 选列保留了 `truncated` 和来源，接口本身没有明细翻页参数。仅看到本次返回值的模型不能推导出全量 60。这里的 60 来自试验预先登记的数据。

- 省略 `fields` 时实测每行返回六列，仍只有两条，且 `truncated=true`。省略 `metric_key` 会被拒绝。
- 条件改为科室 a，返回 d1 和 d3，值为 30 和 10，`truncated=false`。换成无样本的 9 月，返回空数组、未截断及来源。
- `truncated=false` 只说明没有触发本次行数限制。数据是否已同步完整、两期人群是否可比，仍需要业务定义。空结果不能直接当作计数为零。

## 换关键词或临时失权时会怎样

**样本。** 建立 21 个填充分页的指标 m10 至 m30，另有门诊人次、演示金额、无域指标各 1 个，以及停用、其他域各 1 个。指标查询经 [DoctorFieldOptions](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorFieldOptions.java#L29) 和[固定字典 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L4)。下列部分对照使用独立重建的同分布样本。

| 操作 | 实际观察 | 能说明什么 |
|---|---|---|
| 仅传接口编码读取详情 | 有 `optionFields=["metric_key"]`，没有 `options` | 告知哪些字段可查。需要候选时主动传字段 |
| 只传 `options.field` 浏览 | 第 1 页 20 条，游标 m29。第 2 页 4 条，已结束。含无域指标，无停用项及其他域项 | `scope=all` 表示浏览目标接口的全部可用项，是否还有下一页要看 `complete`。无域项被纳入是当前 SQL 的明确行为，实际接入需定义归属 |
| 查不存在的词 | 工具 `SUCCESS`，`scope=matching`，空列表且 `complete=true` | 只说明这个检索词未匹配。可以换词或浏览 |
| 把字段写成 `doctor_id` | 工具 `SUCCESS`，含 `optionsError` 和完整契约，未请求医生候选 | 字段填写有误，不能把报错当作空字典 |
| 模拟医生候选接口 503 | 工具 `SUCCESS`，仍有契约，含 `optionsError`，没有 `options` | [网关保留契约](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L58)，不表示已经查到了指标，不应猜编码 |
| 查到门诊人次后在内存库停用，再取数 | `DENIED` 并告知“指标不可用，请在接口详情中刷新可用指标”。重新查别名返回 0 条 | 读取契约不会锁定字典可用状态，执行前医生服务还会核对 |
| 撤掉内存身份的唯一授权后再次取数和查选项 | 两次 `DENIED`，只观察到 Agent 到网关的请求，未向医生服务转发 | 之前见过接口或编码不能保留新请求的访问权 |
| 用全新调用器直接提交已知且有效的参数 | 取数成功。Agent 没带 `expectedMetadataVersion`，网关仍查详情并授权 | [先读详情是使用指导](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java#L85)。业务接口没有强制要求先执行一次详情工具 |
| 用测试客户端向网关传不匹配的已读版本 | HTTP 409，`NOT_SENT`，未向医生查询接口转发 | [版本比较](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L184)在传入版本时生效，独立于权限判断 |
| 接口摘要可读，另将技能摘要响应设为 503 | `catalogFor` 抛出 `ApiException`，没有返回工具目录 | [技能摘要读取](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L189)是本轮准备的依赖之一。这里没有模拟会话清理或授权数据库故障 |

**技能摘要失败如何处理。** [聊天准备](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L789)取本轮工具时，会依赖[技能目录](../../gateway/src/main/java/com/djzy/assistant/gateway/web/SkillDefinitionController.java#L55)。该接口在读取授权或读取技能说明出错时都可能返回 503。当前无法仅按 HTTP 状态安全地区分两者。建议先区分故障来源。不能确认权限时继续阻断。若授权已核实、只有技能说明暂缺，可评估保留允许直调的健康接口，对必须依靠缺失技能的入口不提供调用。小范围先保留原策略，补清晰的故障来源和重试提示。实际是否需继续提供部分能力，应先检查生产场景的故障比例和可见性要求。

### 改了搜索词，旧游标还会生效

独立样本再增加两个可匹配“门诊”的指标 a0 和 b0。输入“门诊”时，沿用上次浏览拿到的 `m29` 得到 1 条，仅有 `outpatient_visits`。去掉游标重查得到 3 条。两次都显示 `complete=true`。这说明已走到**当前起点之后**的末尾，不能据此证明从头读过所有匹配项。

[工具说明](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L101)要求沿用同一字段和搜索词，[参数校验](../../common/platform/src/main/java/com/djzy/assistant/common/api/EndpointCatalogProtocol.java#L22)检查游标格式，[查询 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L16)按 `metric_key > cursor` 续读。服务器无法从单个编码判定它来自哪个查询。这里是故意传错的边界验证，未证明模型经常这样做，也没有因此越权。

- **统一方案。** 由接口签发包含字段、规范化搜索条件和末项位置的分页凭据，条件改变则提示从头查，仍逐次核权。额外承担游标编码、校验与失效提示的成本。仅当业务需要严格证明已经读全时，再纳入数据修订或一致读取条件。
- **小范围建议。** 先保留编码游标，明确换词、换字段就从第一页开始，结果带回本页实际使用的查询条件及起点，评测加入换词样本。适合帮助选指标，无法据此保证整份目录在并发变更时无遗漏。

## 参数填错为何会提示工具故障

**决定提示的是中间几次错误转换。** 比较的都是同一个已授权接口。把 `month` 填成 `2026-13`，医生服务已经知道月份不合法，到了 AgentScope 却变成“工具暂不可用，请稍后重试”。同一参数再重试也不可能查出结果。

| 输入 | 医生端或网关判断 | 实测 AgentScope 工具状态和正文 |
|---|---|---|
| 省略 `metric_key` | 必填校验，医生端 400 | ERROR · 工具暂不可用，请稍后重试 |
| `month=2026-13` | 月份校验，医生端 400 | ERROR · 工具暂不可用，请稍后重试 |
| 多传 `group_by=dept_code` | 未知业务字段导致反序列化失败，医生端 403 | DENIED · 未找到您有权查看的相关数据 |
| 选列含 `cost` | 选列错误，有 `INVALID_RESULT_FIELD` 专用信息 | DENIED · 不可选的响应字段「cost」 |
| 传已停用的指标 | 指标无效，有 `INVALID_METRIC` 专用信息 | DENIED · 指标不可用，请在接口详情中刷新可用指标 |
| 真正撤权后查询 | 网关未转发 | DENIED · 未找到您有权查看的相关数据 |

1. [医生端错误处理](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/ApiErrorHandler.java#L40)把必填、格式等校验归为通用 400，不带模型可使用的字段提示。多传未知字段会先触发 `HttpMessageNotReadableException`，和无法读取可信身份的情况一起返回 403。
2. [Agent 对 400 的处理](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L373)能识别特定字段错误，无法识别的 400 进入[通用映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L572)。通用错误[构造时正文为空](../../common/agent-spi/src/main/java/com/djzy/assistant/spi/tool/ToolInvocationResult.java#L46)。403 则按权限拒绝处理。
3. [AgentScope 工具适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L198)在正文为空时补出“工具暂不可用，请稍后重试”。本次原始错误结论没有进入该条工具正文。这是应用转换后的行为，未证明最终模型会照搬这句话。

**统一方案。** 在可信身份已核实且错误明确落在业务参数内时，统一返回稳定错误码、公开字段名、原因类别和可修正的约束。复用 DTO 和接口详情中的字段定义，按 JSON 字段名回报 `metric_key`。网关保留明确的拒绝结果，Agent 按通用错误码提供可操作的说明。无法核验调用身份、混合错误或无法确定错误位置时保持原拒绝策略，禁止转发。不向模型展示内部异常、原始报文或用户隐私。

**小范围方案。** 先让医生接口的已知缺参和月份格式错误沿用现有可修正错误返回方式，Agent 只展示白名单提示。多传字段可在已取得参数契约后提示移除，服务端继续独立校验。成本低，其他业务接口仍会重复维护同一规则。建议优先统一错误表达，避免在每个工具中累加按接口名判断的分支。

**验收重点。** 分开验证缺参数、格式错、不支持的筛选、候选暂不可查、明确空结果、失权、服务超时。原样重试不能修复缺参，不能自动去掉用户明确要求的筛选扩大取数范围。写入状态未知时沿用核实流程。

## 金额在哪一步发生了变化

**在 Agent 把网关 JSON 读成通用 Map 时。** 医生服务返回 `1234567890123456.78`，网关响应全串与之相同，工具正文出现 `1.2345678901234568E15`。把后者按十进制展开为 `1234567890123456.80`，相差 0.02 元。仅使用科学计数法并不意味着数值变化，以下逐项作了对照。

[演示表](../../deploy/migrations/V3__doctor_domain_skeleton.sql#L14)的 `NUMERIC(18,2)` 允许这些数值。合成金额指标每次只选一行一列。8 组在医生服务与网关收到的完整 JSON 均相同。将同一网关正文再用 Jackson 指定 `USE_BIG_DECIMAL_FOR_FLOATS` 读取到 Map 并重新序列化，8 组均保留原数值和两位小数。此对照仅发生在试验进程内。

| 医生服务和网关 | 当前工具实际输出 | 工具字符串表示的十进制金额减原值 |
|---|---|---:|
| 0.10 | 0.1 | 0.00 |
| 0.31 | 0.31 | 0.00 |
| 42.10 | 42.1 | 0.00 |
| 9999999999999.99 | 9.99999999999999E12 | 0.00 |
| 99999999999999.99 | 9.999999999999998E13 | −0.01 |
| 90071992547409.91 | 9.00719925474099E13 | −0.01 |
| 1234567890123456.78 | 1.2345678901234568E15 | +0.02 |
| 9999999999999999.99 | 1.0E16 | +0.01 |

这些是刻意覆盖边界的样本，不能推断常见业务的误差发生率。药占比另用 `0.31` 验证，实测原值和“勿直接附百分号或换算”的说明都在工具正文中。真实量纲须由业务确认。

- [下游响应读取](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java#L106)和[网关返回](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L242)都保留了字符串。[Agent 创建默认 ObjectMapper](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L53)，用[非定型 Map 读取](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L586)，再[去除内部信息并重新序列化](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L506)。默认浮点解析在此处可能改变精确十进制值。后面的数字校验无法凭已经变化的输入找回原数。
- 另在本机 Node 单独调用 `JSON.parse`。将原始的 `1234567890123456.78` 按默认数值读取并调用 `toFixed(2)` 得到 `1234567890123456.75`。这是未来开发交互表格时应注意的浏览器数值类型风险，当前聊天并未据此重新计算该金额。

**统一方案。** 业务服务承担金额汇总与舍入，用十进制保留精确原值、单位和显示精度。Agent 读取工具结果时保留十进制值。对需要精确核对的金额列，向浏览器与导出流程交付可无损读取的十进制文本或等价表示，声明类型和精度，排序与聚合优先在业务端执行。展示可用业务格式化值，禁止用浏览器双精度近似值反写或生成核实结论。普通数量和近似展示按各自约定，不必把所有 JSON 数字改成字符串。

**小范围方案。** 先限定在 Agent 的业务响应解码，使用保留十进制的读取配置，沿用当前路由字段过滤、来源和截断提示。对照试验说明这一步足以保住样本中模型前的金额。开发时还要核对嵌套结构、科学计数法、工具转存和读取方对实际数值类型的假设。交互结果、前端再算和文件导出仍需单独验收。

**建议先把数字原值与参数反馈合并为一组开发候选。** 前者避免模型拿到失真的输入，后者让它知道何时能根据契约改参数。原始金额在工具前已发生变化时，再复杂的模型提示和算式校验都不足以恢复精度。

## 验证依据和后续边界

对本地 20 份核心 Java 源文件用 JDK 21 在内存编译，与调用时使用的 `target/classes` 对照，生成的 49 份类文件均逐字节一致。另核对目录注册、绩效查询和指标字典的 3 份 Mapper XML，源码与加载副本一致。对照只覆盖本次选取的类和文件，不代表完整构建或部署验证。

本轮能够验证工具接口的可用信息和程序对给定参数的处理。真实模型是否会主动查别名、正确使用游标、识别无数据与错误、按口径解释金额并避免错误因果关系，仍需[脱敏业务题](research-skills-quality.md#13-业务评测)。未使用真实医院数据、未修改项目代码和运行配置、未发起收费模型请求。
