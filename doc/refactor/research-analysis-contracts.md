# 两期分析的参数嵌套后，Agent 还能一次查到指标吗

[返回本轮总览](research-workflows.md) · [现有查询的真实输入输出](research-call-chain.md#一次查契约和指标候选随后取业务数据) · [现有参数反馈](research-call-chain.md#参数填错为何会提示工具故障) · [范围预检](research-query-options.md#预检通过的请求也可能查错范围)

**保留顶层 `metric_key`，把前后两期日期分别放进对象，能复用现有选项查询方式。** 如果把动态指标也放进子对象，扫描能读到注解，但网关从顶层提取的可查字段为空。模型换个字段名再试也无法取得候选。现有医生绩效接口的顶层指标正常，以下嵌套情形是为后续分析设计的内存试验。

## 决定选项能不能查到的四步

1. [注解扫描](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L121)按 JSON 名称生成属性。动态选项字段有 `x-field-options`。嵌套对象可以有自己的属性和标记。
2. [通用协议](../../common/platform/src/main/java/com/djzy/assistant/common/api/EndpointCatalogProtocol.java#L14)从参数契约最外层的 `properties` 提取 `optionFields`，没有递归遍历。字段名[校验规则](../../common/platform/src/main/java/com/djzy/assistant/common/api/EndpointCatalogProtocol.java#L22)只收 1 至 64 位字母、数字或下划线，点号和方括号都不符合。
3. [Agent 工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L101)向模型说明如何同时申请详情和候选。[网关详情](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L55)核对名称是否合法、是否属于这个接口的可查字段。失败时返回契约和 `optionsError`，不会向业务服务请求该字段。
4. 通过后，[网关按当前身份再核对接口资格](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L177)，交给[医生选项处理方法](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorFieldOptions.java#L29)。目前它明确要求接口为 `doctor.performance`、字段为 `metric_key`。新增接口即便沿用同名字段，也要在业务端明确支持它和它适用的指标范围。

这里的“一次”指一次 `interface_details` 能取得参数说明和一页候选。选定指标后仍由 `call_interface` 取业务数据。无匹配、候选未读完、暂时核实不了是不同情况。

## 九次详情请求的结果

固定授权且只放一个合成指标 `x1`。调用实际网关详情方法，按不同 DTO 替换内存中的参数契约。表中“转交”表示网关控制器调用选项提供方的次数。九次均返回 HTTP 200，均带 `paramSchema`。

| 参数形状 | 请求的字段 | 顶层清单 | 转交 | 详情中的结果 |
|---|---|---|---:|---|
| 现有绩效 Args | metric_key | metric_key | 1 | 1 个候选 |
| 现有绩效 Args，搜索 missing | metric_key | metric_key | 1 | 0 个候选，有正常结果页 |
| 顶层指标和枚举，期间为两个对象 | metric_key | metric_key | 1 | 1 个候选 |
| 顶层另加动态分母 | denominator_key | denominator_key、metric_key | 1 | 医生端不支持，详情含错误 |
| 指标移入 measure | measure.metric_key | 省略 | 0 | 字段不匹配 |
| 同上，改试裸名称 | metric_key | 省略 | 0 | 字段不匹配 |
| 指标移入数组项 | measures[].metric_key | 省略 | 0 | 字段不匹配 |
| 顶层 JSON 字段名直接带点 | measure.metric_key | measure.metric_key | 0 | 进了清单，仍未通过名称校验 |
| 顶层数组标记为动态选项 | metric_keys | metric_keys | 1 | 医生端不支持，详情含错误 |

**对模型和页面的影响。** 应读 `options` 与 `optionsError`。正常空页结合 `scope`、`complete` 判断搜索范围，非末页可带 `nextCursor` 续查。字段不匹配时只改用已列出的合法字段。业务端无法核实时不猜编码，也不把失败解释成“系统没有这个指标”。指标选项的路径与返回值裁剪路径分别有自己的协议，不能通过套用返回字段的写法解决。

## 能生成结构，不保证组合有效

| 内存样本 | 实测 | 建议 |
|---|---|---|
| 嵌套 record 加 `@Valid`，方法为枚举 | 可生成期间字段和三种方法枚举 | 固定计算方式使用枚举。只公布业务上支持的组合 |
| 去掉嵌套字段的 `@Valid`，或把期间改为 `LocalDate` | 这两种样本分别被当前扫描器拒绝 | 当前按支持的日期字符串写明格式，业务端严格解析 |
| 起止都是 `@NotBlank String`，起日 9 月 30 日、止日 9 月 1 日 | Bean Validation 未报错 | 业务端判断先后、边界、时区、重叠和可用粒度。接口说明和执行规则保持一致 |
| `@NotNull @Valid @Size(min=1,max=4)` 的对象列表 | 空列表被拒，只有一个 null 的列表通过。元素契约也允许 null | 列表数量与元素是否合法分开检查。试验中的 4 仅用来核对约束，未设定产品上限 |
| `List<@NotBlank String>` | 当前扫描器拒绝生成 | [项目扫描器](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L247)对容器元素约束有限制，不能直接把 Jakarta 支持的能力当作已支持 |
| 第一项的空编码，Java 属性 code 对应 JSON 字段 metric_key | 校验器指出 `measures[0].code` | 给模型的错误应定位到请求中真实存在的字段，例如 `/measures/0/metric_key`，避免模型增添错误的 code 属性 |

[已有互斥规则](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L204)适合声明多个输入只能选其一。日期先后、分母能否用于这个指标、当前授权范围能否查到前期数据，仍要在业务层判断。前面的校验结果只代表 DTO 层，不能据此推断真实接口一定会接受倒序期间。

## 接入选择

**统一做法，适合多组指标独立选项。** 扩展通用协议，由注解扫描生成可查的结构化字段路径，字段段名取 JSON 名，数组项用独立的数组标记。目录、详情、Agent 工具、网关和业务提供方沿用同一规则。业务提供方只接收已声明字段和允许的依赖参数，按当前用户确定候选。对同一路径不同数组项需要不同选项的情况，带上所需的最小依赖，例如当前指标编码。避免向候选查询附送整份业务请求。

- **选择字段时**要能表达“每项的指标编码”，与具体下标无关。若需多个候选，按需选字段和分页，不一次拉取全部字典。
- **报告错误时**要能表达“第一项的指标编码”，使用请求中实际的下标和 JSON 名。可复用 [JSON Pointer](https://www.rfc-editor.org/rfc/rfc6901) 定位具体值。标准没有通配下标，不能把带星号的模板当作标准指针。
- **控制投入**时优先复用现有授权、DTO 注解和契约生成。增加声明与业务处理能力的一致性核对，不在管理端再维护一份字段路径。代价是跨模块协议和提示、错误展示都要同步调整，单改正则不够。

**小范围做法，适合一项指标对比两个期间。** 仍用顶层 `metric_key`，前期和后期各用一个 `@Valid` 对象。固定方法交给枚举。业务端明确新分析接口和可选指标的对应关系，执行前检查日期、方法、授权和齐备性。若分母已由指标定义确定，不让模型另挑一个。可先补充具体参数错误及可修改位置。缺点是无法在一次请求中分别配置任意组的动态分母、维度和指标。

下面只示意候选业务入参。试验的 `x1` 只代表字典里存在一项，不表示现有接口能执行这条请求或该指标可按就诊次数计算。

> **第十轮补注。** 若下例要覆盖完整八月和九月，两个 `end` 均应理解为不包含该日。与[初稿包含末日的示例](data-analysis-design.md#agent-如何表达问题)存在歧义。这里保留当时的示例，正式接口建议按[统一日期约定](research-calendar-contract.md)明确表达，避免多算一天。

```json
{
  "metric_key": "x1",
  "method": "TOTAL",
  "prior": {"start": "2026-08-01", "end": "2026-09-01"},
  "later": {"start": "2026-09-01", "end": "2026-10-01"}
}
```

**建议先用小范围做法。** 用户最初问两期方案张数、停开人数、下降名单，统计对象明确时无需多组动态字段。若业务明确需要多项指标且各自依赖不同候选，再选统一做法。若要两个固定口径并排比较，也可以用同一批次的两次独立查询，前提是业务端确实能定位相同的数据批次。

## 验证边界

扫描原 Args 与八个试验 DTO，另测集合元素注解。采用 JDK 21、Hibernate Validator 8.0.2.Final、H2 2.3.232、实际 `DoctorFieldOptions` 和 `JdbcMetricDictionary`。内存重编的 11 份源码、25 个类及三个 Mapper XML 与加载版本一致。Mockito 代替授权目录并固定可见性，把选项提供方的非成功响应映射为 null，因此这里验证了控制器和业务提供方的判断，未验证真实网络错误映射、跨节点权限、实际模型纠错或新增业务接口。

[Jakarta Validation 3.0 容器元素约束](https://jakarta.ee/specifications/bean-validation/3.0/jakarta-bean-validation-spec-3.0.html#constraintdeclarationvalidationprocess-containerelementconstraints)可用于核对框架能力。[JSON Schema 条件约束](https://json-schema.org/understanding-json-schema/reference/conditionals)适合表达可静态描述的字段依赖。是否能通过当前扫描器、网关预检与模型工具契约仍要分开验证。
