# Agent 接口详情、指标字典与工具结果设计

2026-12-12 · 主线 T1-50 · 已按确认的业务口径结项。[实施记录](2026-12-12-implementation.md)

本篇覆盖接口及模型可见信息。聊天与确认、资料生命周期、管理授权、审计和部署的补充检查见 [T1-51 全项目业务状态与操作语义审查](project-behavior-audit.md)。

本次需求是借鉴 `owl-java`，在接口注解上显式指定请求和返回实体，把字段格式、业务含义和可选指标准确告知 Agent。检查整个项目里会让模型猜参数、猜返回值或猜下一步的地方，逐项给出改造和验收方案。本轮只记录设计。

## 一、盘点结果

以 `data-assistant` 提交 `e74fc27` 为基线，扫描生产源码中全部 `@AgentEndpoint`，沿业务 DTO、MyBatis 查询或处理逻辑、服务内部目录、网关、AgentScope 工具输入和输出追踪。另核对管理端接口详情、话术生成技能、后台计划、脚本、报告、大结果回读，以及知识检索的两个 Python 适配服务。普通管理 CRUD、内部建索引和原文下载按其调用方核查；它们有各自的访问边界。

**在本机现有编译产物上直接调用项目扫描器，10 个接口均生成了入参说明，5 个没有生成出参说明。** 另 5 个生成的是结构，字段的业务含义仍有缺口。下表的“有／缺”是该次调用 `outputSchemaOf` 的结果。其余结论来自源码、SQL 与仓库中的既有验证记录。本次未调用模型、未查询生产数据，也未把静态可达分支当成已发生的用户故障。[扫描器](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L99) · [生成器](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L37)

| 现有接口 | 出参说明 | 模型在调用前最容易判断错什么 | 对应改造 |
|---|---|---|---|
| `doctor.list` | 缺 | 可从哪些记录得到医生及科室、名单是否完整、下一步取哪一列 | ②③ |
| `doctor.performance` | 缺 | 有哪些指标、哪项统计定义符合用户原意、数值和单位怎么解读 | ①②③ |
| `doctor.export.upload` | 缺 | 谁提供文件内容和会话、上传成功后是否一定有下载链接 | ④ |
| `knowledge.libraries` | 有 | 两组能力列表是否代表已经有索引可查 | ⑤ |
| `knowledge.search` | 缺 | 原文、模型判断、图谱关系、来源不全分别支持什么结论 | ⑤⑥ |
| `scheduled-task.list` | 缺 | 计划编号和执行编号取哪一项，“最近”指哪次执行 | ⑦ |
| `scheduled-task.create` | 有 | 一次性时间和 Cron 如何二选一、默认值是什么、回执证明了什么 | ⑦ |
| `scheduled-task.update` | 有 | 哪些字段可省略、何时重算时间、怎样核对改后的完整规则 | ⑦ |
| `scheduled-task.delete` | 有 | 删除的是计划还是某次执行、历史聊天结果是否保留 | ⑦ |
| `scheduled-task.resolve` | 有 | 参数 `id` 实际指待核实执行，结案需要哪种用户指令 | ⑦ |

模型接收信息有三个时点。它先根据**候选目录**选接口，再从 `interface_details` 读**执行前说明**，最后从 `call_interface` 得到**实际结果或错误**。管理端生成技能还走另一条元数据查询。只增加 Java 注解，只能解决第一段数据来源问题；三种模型输入都要核对。[网关目录与详情](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L31) · [模型工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L83) · [技能草稿生成](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L100)

## 二、借鉴 owl-java 后的推荐架构

参考项目本机版本 `c8d075bf0` 的注解实际名为 `@ClawAgentEndpoint`。其 `doctor.query` 把请求 DTO 和响应 VO 写在注解上，尽管 HTTP 方法声明为 `ResponseEntity<String>`，元数据服务仍能分别按两种实体生成说明，授权详情同时交付两份 Schema。`@ClawAgentField` 还可以给多示例、枚举标签、条件必填、单位、取值来源及缺值策略。它在缺少响应类型时告警并给空对象，部分字段的描述会退回字段名。因此显式实体解决的是“从哪里读定义”，定义与线上 JSON 一致还需要校验。参考代码均在另一仓库。[注解](E:/djzyProjects/agent/owl-java/eladmin-system/src/main/java/me/zhengjie/modules/claw/agent/annotation/ClawAgentEndpoint.java) · [字段](E:/djzyProjects/agent/owl-java/eladmin-system/src/main/java/me/zhengjie/modules/claw/agent/annotation/ClawAgentField.java) · [真实接口](E:/djzyProjects/agent/owl-java/owl/src/main/java/me/zhengjie/modules/claw/agent/api/ClawAgentController.java) · [生成](E:/djzyProjects/agent/owl-java/eladmin-system/src/main/java/me/zhengjie/modules/claw/agent/service/ClawAgentApiMetadataService.java) · [授权投影](E:/djzyProjects/agent/owl-java/eladmin-system/src/main/java/me/zhengjie/modules/claw/agent/service/ClawAgentPermissionQueryService.java)

**推荐统一方案。** 业务服务拥有接口定义和实际取值，网关裁决“当前用户能看、能用什么”，Agent 负责将同一份定义变成本轮可选的工具和参数。保留现有统一调用、按需读详情、服务验签、权限复核、写确认和用户隔离。新增指标日常只维护字典，新增业务接口日常只维护其代码声明。沿用 MyBatis XML 管理 Java SQL。

| 谁负责 | 具体交付 |
|---|---|
| 业务接口及 `common/endpoint-catalog` | `@AgentEndpoint(requestType = Args.class, responseType = PerformanceResult.class, …)`。请求类表示 `ApiEnvelope` 内的业务参数，响应类表示成功响应的实际 JSON。生成器收集序列化字段、验证约束、值来源及关联规则。读写、确认沿用原注解。 |
| 业务服务 | 业务 DTO 真正用于收发。提供字典选项、业务有效性校验、公开错误和结果语义。SQL 列映射到具体行类型，平台注入字段归可信适配器。 |
| 网关 | 依当前角色、可用服务与调用场景生成目录和详情。用户授权后的选项查询与执行走同一权限边界。管理编辑视图另外验管理员身份。对外隐藏内部地址、路由、存储键和签名材料。 |
| Agent 与 AgentScope | 候选给用途和关键区别，详情给完整业务字段、约束、取值入口、输出及错误语义。执行结果按同一公开结构返回。用户身份、契约版本、请求号和确认凭据均由程序传递。 |
| 管理平台 | 管理员可预览“模型在选择时看到什么、读详情后看到什么”，并看到契约问题。话术生成技能使用同一份业务说明，草稿仍需人工采纳，权限仍通过现有角色配置。 |

### 一份详情具体要交付什么

沿用现有公开字段 `endpointCode/name/summary/whenToUse/whenNotToUse/write/confirmation/paramSchema/resultSchema`。补足以下信息。普通调用方继续可用原工具签名；只有要展开动态选项时才多传 `options`。

| 详情中的信息 | 谁提供 | 以医生绩效为例 |
|---|---|---|
| 字段定义与约束 | DTO 的 Jackson 名称及 Java 类型、Bean Validation、字段说明 | `month` 必填、按年月整串匹配；`metric_key` 必填字符串；只在用户指定医生或科室时填写筛选。 |
| 值的出处 | 字段声明关联字典实现，或关联另一个已授权接口的具体结果路径 | `metric_key` 可按编码、名称或别名查候选，Agent 按统计定义选择。`doctor_id` 来自医生名单的 `rows[].doctor_id`。示例单列为 example，不参与候选校验。 |
| 成功结果、涵盖范围及依据 | 业务响应实体与实际查询 | `rows[].metric_value` 的含义来自本次所查指标；`truncated` 表明是否达到业务行数上限；`provenance` 解释指标和时间。未知单位允许缺失。 |
| 修正或继续的方式 | 业务公开错误与结果状态 | 指标失效可刷新选项。查无记录表示该条件下没有数据。返回未列全时给真实的续取方式。 |
| 本轮能否使用 | 网关按当前身份、技能、会话模式计算，Agent 再结合本机工具能力 | 读取权限、直调或专属技能、写操作是否需要确认。预览不能充当执行授权。 |

### 口径字典统一接入方案

2026-12-12 已确认，首个接入字段是医生绩效查询 `doctor.performance` 的 `metric_key`。复用现有管理端、指标表和数据库。已接通的开发内容和验收边界见[实施记录](2026-12-12-implementation.md)。

管理员通过话术新增、匹配及补充指标的两个入口、八个环节、字段依据和保存规则，见[口径字典智能填写与使用设计](metric-dictionary-authoring.md)。

1. **管理员维护一份指标定义。** 名称、编码、统计定义、别名、单位和启用状态沿用现有字典。业务接口在字段声明中指明它使用哪一组指标，多个查询接口可以引用同一份定义。
2. **Agent 按需读定义。** 通过现有 `interface_details` 请求目标接口的字段选项。网关沿用当前用户对目标接口的授权，业务服务返回该字段适用且用户可见的定义。模型结合用户原话和统计口径自行选码；本轮已掌握编码和含义时可直接执行。
3. **医生服务校验并查询。** Agent 通过现有 `call_interface` 提交选定的编码。网关复核调用权限，医生服务按与选项查询一致的适用范围校验实际编码与启用状态，执行固定的 MyBatis 主 SQL，并随结果返回可用的口径和来源。
4. **以医生绩效验证后推广。** 验收同一用户能否读到适用定义、使用该编码成功查询，以及指标在两次调用之间被停用后能否收到准确反馈。其他查询接口随后按各自字段声明复用同一流程。

接入时可在现有 `/v1/permission/endpoint/resolve` 增加可选的字段选项请求。网关复用 `findAccessible`，再按已登记接口把字段、检索词、游标及可信调用上下文送到业务服务的内部只读入口。业务服务只接受该接口已声明的字段，通过 MyBatis 参数化查询返回可见选项。服务故障、非法字段和当前筛选无匹配分别处理。静态详情只引用选项入口，小字典可在本次授权请求中内联。

### 一个真实问题如何走完

以“查 2026 年 8 月的药品占比”为例。以下是**拟议交互**，字段名用于说明设计。

1. 模型先看到 `doctor.performance` 可以查指定月份绩效，读详情后得知 `month` 的格式和 `metric_key` 的取值来源。详情可以列出本接口全部少量授权指标，或给出查询入口及是否已列全。
2. 需要确认候选或口径时，模型可调用详情工具，传 `{"endpointCode":"doctor.performance","options":{"field":"metric_key","query":"药品占比"}}`。服务按启用状态、适用业务域和当前身份检索，返回编码、名称、命中的别名和口径，标明本页是否完整。仓库种子字典中“药品占比”是“药占比”的别名，编码为 `drug_ratio`。[字典数据](../../deploy/migrations/V5__metric_dictionary_spec_fields.sql#L47)
3. Agent 根据用户原意和“药品收入占医疗收入的比重”这一定义选定指标，通过 `call_interface` 提交 `{"endpointCode":"doctor.performance","args":{"month":"2026-08","metric_key":"drug_ratio"}}`。若已从本轮接口详情或可信上下文确定编码和含义，可直接提交。若检索词没有命中，可改用业务名称、查询候选编码或浏览其他授权选项。能从定义区分时由 Agent 选择，仍有两种合理解释时才请用户澄清。核对后没有合适指标时说明可查范围，查询服务异常时说明暂时无法核实。
4. 服务再次检查授权和指标有效性。若字典在两次请求间停用了该指标，返回可识别的“指标已不可用”及刷新入口。成功时才返回医生绩效行及口径；能否把原始值写成百分数要看实际返回的展示规则。

**曾比较的小改动方案。** 保留由签名推断实体，先改医生响应为具体 DTO，另加经角色授权的 `doctor.metrics` 只读接口提供指标搜索和分页，并让草稿与管理端补读 `resultSchema`。这能先接通医生查询，但每种动态选项都要单独接入并维护来源权限。已选定上文的统一接入方案，首批开发复用目标接口权限和现有工具。

### 一次调用读取接口详情和动态选项

2026-12-12 T1-52 已完成，保留显式字段。Agent 从授权目录取得合法字段名，首次读取详情时即可明确传入 `options.field`。同一接口声明多个动态字段时，请求中的字段名确定本次查询的候选来源。

| 改造位置 | 约定 |
| --- | --- |
| 业务接口目录 | 从注解与 DTO 生成的参数 Schema 提取 `x-field-options` 字段，将 JSON 字段名投影为精简摘要中的 `optionFields`。以已有字段声明为唯一来源。候选值按需读取，支持同一接口声明多个动态选项字段。 |
| 网关与授权 | 在当前用户的可用接口目录中返回该接口的 `optionFields`。收到详情请求时，沿用现有目标接口授权、当前契约字段校验和签名选项查询。执行前继续核对实时权限和契约版本。 |
| Agent 工具 | 把接口对应的 `optionFields` 放入模型可见的候选说明。查询需要动态取值时，首次调用 `interface_details` 即可传入 `options.field` 和可选的 `query`。普通详情查询只传 `endpointCode`。多个字段时由模型根据当前问题明确选择字段，分页沿用 `nextCursor`。 |
| 业务查询 | 继续由模型结合用户原话和指标定义选择候选编码，并通过 `call_interface` 提交参数。医生服务复用现有字典查询、编码校验、原值返回和固定 MyBatis SQL。 |

例如用户询问「查 8 月的门诊量」，Agent 在工具候选中看到 `doctor.performance` 的 `optionFields` 包含 `metric_key`，首次调用 `interface_details` 的参数如下。

```json
{
  "endpointCode": "doctor.performance",
  "options": {"field": "metric_key", "query": "门诊量"}
}
```

详情返回入参、出参与该字段的候选项。候选包含编码、名称、别名、单位和定义，供 Agent 结合用户原话判断。Agent 核对「门诊人次」的口径后，使用候选给出的 `outpatient_visits` 调用 `call_interface`。候选存在歧义时比较定义或向用户澄清，查无匹配时可换词或分页浏览，候选服务不可用时说明暂时无法核实。明确匹配时，以一次详情调用加一次业务调用为目标。

**验收条件。** 使用同一模型和同一批授权问题，核对实际工具记录。对现有字典可明确匹配的门诊量问题，目标是一次详情调用加一次业务调用，并核对选中的编码、业务结果和出处。另覆盖不含动态选项的接口、多个选项字段、空候选、分页、无权用户以及目录返回后撤权或字段变更。记录调用次数和耗时，以实测结果说明效率变化。发布采用同一维护窗口整套替换。

**验收记录。** 使用真实模型查询隔离库的合成医生绩效。工具记录显示一次 `interface_details`（`metric_key`、搜索词「挂号人次」）和一次 `call_interface`（`2026-08`、`outpatient_visits`），所得原值与合成数据一致。真实网关实测了普通接口摘要省略动态字段、空匹配、无效字段、分页 20 加 1 条、匿名请求拒绝，以及用户读过目录后撤权再查详情被拒绝。目前实测的业务接口只有一个动态字段。涉及的 Maven 模块测试及前端生产构建通过。

### Text → DSL 查询设计

2026-12-12 已确认采用统一查询契约，先在 `doctor.performance` 验证。这里的 DSL 指现有 `call_interface` 接收的结构化业务请求。Agent 根据用户原话选择接口、填筛选条件和所需的返回字段。开发人员在 MyBatis XML 中维护固定主 SQL，明确查询列、数据来源、排序以及允许的可选条件。MyBatis 用绑定参数接收业务值，模型提供的字段名只参与 Java 层的结果选择。[现行绩效接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java) · [现行查询 XML](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml)

用户问“查 2026 年 8 月各医生的门诊量，只给我医生姓名和门诊量”。Agent 从接口详情得知月份格式，从口径字典查到“门诊量”的编码，然后提交以下请求。医生绩效通过 T1-54 的公共响应处理自动校验 `args.fields` 并选择返回列。

```json
{
  "endpointCode": "doctor.performance",
  "args": {
    "month": "2026-08",
    "metric_key": "outpatient_visits",
    "fields": ["doctor_name", "metric_value"]
  }
}
```

| 执行环节 | 约定 |
|---|---|
| 读详情、选参数 | 请求实体声明字段含义、必填条件和取值来源。月份来自用户，Agent 根据语义选择业务支持的指标，医生或科室编码可从已授权的医生名单取得。小字典可列全，大字典可按编码、名称或别名检索并翻页。详情工具的 `options` 用于发现取值和核对定义，执行请求的 `args.fields` 用于选返回列。 |
| 执行固定查询 | 网关在调用时复核接口权限，业务服务根据可信身份核验范围、筛选条件及选列。绩效查询固定按月份和指标取数，按需加上医生或科室条件。`outpatient_visits` 是传给 `metric_key` 的指标值，`metric_value` 是该指标在每条结果里的数值。 |
| 选择返回字段 | 接口声明具体的结果行 DTO。模型在详情里看到的可选字段、服务端的选列校验和 Java 返回行使用同一份公开字段定义。显式请求不支持的列时，返回可纠正的字段错误。省略 `fields` 时保留现有默认六列和排序。选两列只裁剪 `rows` 中的各行，仍返回 `httpPath`、`truncated` 和 `provenance`，保留可用的指标口径、来源和审计行数。现有 Map 行与审计接口的兼容迁移见下文第③项。 |
| 解释统计粒度 | 在详情里写清一行代表什么。按科室筛选得到该科室的医生明细，只取科室和数值两列仍是医生明细。若要“各科室合计”，应选择有明确聚合口径的独立固定查询。缺少这种查询时，向用户说明当前可提供的明细范围；尤其是占比类指标，不能自行相加。 |

**取舍与验收。** 仅给医生绩效单独增加结果行、选列参数和字典入口也能满足本例，但下一个查询接口还要另做字段说明和校验。已选定在现有接口契约中统一定义这套行为，医生绩效作为首个接入点。用同一月份和指标核对三次调用：省略 `fields` 返回兼容的默认结果，指定两列只返回两项行字段且保留来源和截断信息，请求无效列能获得可纠正的错误。再分别用“只查某科室的医生”和“按科室合计”验证服务与 Agent 对查询粒度的理解。以上为开发后的验收条件。

### 方法签名推断类型与自动选列

2026-12-12 T1-54 已完成。开发者声明业务接口和 DTO，业务方法直接返回已经组装好的响应对象。框架负责生成接口详情、校验选列请求和按要求输出字段。

1. **方法签名提供类型。** 复用 `RegisteredRouteCatalog` 的类型推断。`ApiEnvelope<Args>` 中的泛型提供业务入参；`PerformanceResult` 或 `ResponseEntity<PerformanceResult>` 提供响应类型。`@AgentEndpoint` 继续声明编码、业务说明、读写和确认策略。迁移现有接口后，移除重复的 `requestType` 和 `responseType` 声明及对应的比对分支。遇到 `Object` 或 `ResponseEntity<?>` 等无法确定响应结构的签名，应在启动校验时指出接口和类型问题，由开发者改为明确的签名。复用 Spring 已能解包的类型，复杂泛型按实际签名核验。[当前类型推断](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L159)
2. **DTO 声明可选字段。** 在请求 DTO 的 `fields` 上用 `@AgentResultFields`，在允许选择的响应 DTO 字段上用 `@AgentField(selectable = true)`。字段清单使用真实 JSON 名称，支持多层对象及数组。类型明确的 Map 用 `groups.*.value` 选择每个键对应的 `value`。未声明内部结构的 JSON 可以整字段开放。服务启动时生成字段清单，`interface_details` 直接提供合法字段名和说明，请求校验和响应输出共用同一份清单。`@AgentField(options = true)` 仍用于提示 Agent 按需读取入参候选，例如从口径字典取得 `metric_key`。
3. **框架自动处理读请求和 JSON 响应。** 在进入业务方法前校验 `fields`，无效字段返回明确的字段错误。业务方法执行既有的授权、筛选、查询和计算，可以组合多条 MyBatis 查询、Java 计算和其他服务结果。方法正常返回后，由 Spring MVC 的 `ResponseBodyAdvice` 在写出 JSON 前裁剪已组装的对象。处理范围为已声明选列能力的 JSON 成功响应，业务方法直接 `return result`。
4. **保留响应含义。** 省略 `fields` 时，按接口定义输出默认字段。选列对列表中的每一项使用同一规则，保留已按契约序列化的空值，以及通过 `always` 声明必返的来源、口径、分页和截断状态。选列参数只控制响应形状，业务筛选条件继续用绑定参数传给固定 MyBatis SQL。可独立省掉某条昂贵查询时，由该业务接口根据实际依赖做优化。

以下是通用声明示例。医生绩效使用 `relativeTo = "rows"` 让调用者直接填写行内字段，保留 `httpPath`、`truncated` 和 `provenance`。

```java
record Args(
    String month,
    @AgentResultFields List<String> fields
) {}

record ReportRow(
    @AgentField(description = "医生姓名", selectable = true)
    @JsonProperty("doctor_name") String doctorName,
    @AgentField(description = "门诊人次", selectable = true)
    @JsonProperty("outpatient_visits") Integer outpatientVisits
) {}
```

**实施与验收。** 医生绩效已改用公共选列，沿用原有月份、指标筛选和固定 MyBatis SQL。用签名 HTTP 核对真实医生绩效响应，以及在隔离数据库中经两条 SQL 组装的嵌套响应。验收覆盖具体 `ResponseEntity` 的类型推断、目录字段清单、嵌套数组与对象、类型化 Map、空值、默认输出、必返信息，以及错误路径在业务执行前被拒绝。接口契约、医生服务、网关和 Agent 工具相关的 88 项现有测试通过。

### 指标别名与模型语义判断

已确认保留口径字典。别名帮助发现候选，指标定义、单位和统计依据帮助 Agent 选参和解读结果。模型可以理解未登记的说法、提出候选编码，也可以舍弃字面匹配但口径不符的候选。执行接口接收模型实际选择的编码，业务服务复核该编码是否存在、启用、适用于该接口和当前身份。执行条件与用户是否说过某个别名、模型是否先调用过字典无关。服务端发现取值无效时返回可纠正的错误，不用字典首项替换模型的参数。

| 开发后要验收的提问或动作 | 预期行为 |
|---|---|
| “每一百元医疗收入里，有多少来自药品？”这句原话没有登记成别名。 | Agent 可以从这句话推断“药品收入占医疗收入的比重”，结合指标定义选择 `drug_ratio`。当已有上下文足以确定编码及口径时，可以直接传参。 |
| “门诊人数，同一个人来两次只算一个。”演示字典把“门诊人数”列为门诊人次的别名。 | Agent 应识别“去重人数”与“挂号人次”的区别，即使只命中一条别名也应继续找合适指标。若可用指标只支持人次，就如实说明。这个场景可验证模型能否纠正误导性的别名。[演示定义](../../deploy/migrations/V5__metric_dictionary_spec_fields.sql#L39) |
| Agent 提出的编码已停用、无法识别或当前用户无权使用。 | 执行层按实际状态与现有授权规则处理。Agent 可重新读取本人可用选项，再核对统计含义。一个编码能通过服务端校验，只证明它可执行，是否符合用户原意仍需结合上下文判断。 |

## 三、逐项改造与验收

### ① 接口类型、字段约束和完整性

- **类型和真实 JSON 对齐。** 当前输入从 `ApiEnvelope<Args>` 提取，输出遇到 `Object`、接口类型或不支持的成员会整份返回空。早期方案通过注解显式声明输入和成功输出实体。T1-54 已确认采用具体方法签名作为类型来源，详见[方法签名推断类型与自动选列](#方法签名推断类型与自动选列)。确需自定义序列化或多态输出时，按明确的结果类型及实际 Jackson 响应核对契约。泛型按已绑定参数展开，需要时用具名具体类型；无参、无正文、动态扩展字段分别表示。应用的 Jackson 命名、日期模块、字段包含规则与验证器是判断线上的依据。不要靠字段名生成业务解释。[类型解析](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L160) · [现有字段注解](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentField.java)
- **缺失、为空和约束要分清。** 当前输出引用字段统一可空，缺少必定返回的字段清单。`@NotBlank` 只表达为最小长度，纯空格仍符合该描述。Java 的整串匹配与 JSON Schema 的 `pattern` 子串匹配也有差异。建议按输入和输出分别表达字段是否出现、允许空值、格式、单位、固定枚举各值含义和跨字段约束。支持所需的 UUID、时间及业务枚举。只声明程序兑现的默认值。无法等价表达的校验保留服务端校验，向模型给出明确的业务要求和错误码。固定输出的未知字段策略应和实际序列化演进规则一致。[生成逻辑](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L121)
- **验收。** 对每个接口比较声明、生成结构、Jackson 序列化输出和模型所见 JSON，包含有值、空集合、可省略、显式空值、枚举、错误输入。新增或已迁移的接口遇到类型不符、漏声明的业务输出时，在构建或发布校验定位具体接口和字段；未迁移接口明确列出契约状态和缺失原因。单个迁移错误不能让健康接口一起从用户目录消失。

### ② 指标字典、编码来源和医生名单

- **动态选项归业务服务。** `metric_key` 目前只有一个 example；执行 SQL 仅按编码和启用状态匹配。管理端字典已有名称、别名、域、单位及定义。统一方案给字段声明“固定枚举／运行时字典／上游返回字段／用户输入／平台提供”中适用的来源。字典标识通过代码绑定到受控读取实现，网关按**当前用户对目标接口**的可见性核验，可信业务服务按相同适用范围查字典。只允许登记过的字段和值源，不能指定表、SQL 或任意地址。字典展示和最终执行使用同一判定逻辑。医生与管理服务默认库地址一致但支持分别配置，部署时应明确指标权威库或既有业务读取接口。[现行字段](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L84) · [执行查字典](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml) · [管理端字段](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcMetricAdminRepositoryMapper.xml)
- **可以找全，也能按名称找。** 小集合返回全部有效选项及 `complete=true`；大集合按关键字、上下文和稳定游标取页，返回 `items/nextCursor/complete`，明确“列全”是指所有适用值还是本次筛选的匹配。选项给编码、名称、匹配别名、定义、单位和时间口径，详细公式按需读。空结果、筛选歧义、服务暂不可用分别返回。先盘点历史无域和跨域字典项，明确归属后再收紧执行，避免一上线就拒绝现有合法编码。后台字典变更无需重新发布技能或接口。字典空值可以表达“未配置”，不能补写假定义。
- **医生与科室属于业务查询结果。** 现在 `source="doctor.list"` 只有接口名，名单的可选 `dept_code` 又引用自身。声明结果路径 `rows[].doctor_id`、`rows[].dept_code`、显示名及筛选条件。初次可无参查名单，有同名医生时给出科室供消歧。无权读上游时只提示本次无法取得可信筛选值。当前名单是从 `doctor_metric` 去重取得，设置行数上限，不能用它证明某医生不存在或覆盖全院名册。返回 `truncated`、排序、覆盖范围，需取全时提供有稳定排序的后续页或使用权威名册。[医生名单](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorListApi.java) · [两种查询的 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml)
- **验收。** 关键词空结果只说明本次筛选没有命中。验证可继续按业务域浏览授权候选，再用未收录但含义明确的说法、命中错误别名、同名不同口径分别检验选择与澄清。另覆盖两个权限范围、指标新增或改名、读详情后撤权或停用、字典暂不可读、选项超过一页、同名医生及名单截断。模型能取得所有获准选项，实际调用仍由服务端把关。

### ③ 医生绩效的结果、数值和口径

- 名单行声明 `doctor_id/doctor_name/dept_code`；绩效行再声明 `stat_month/metric_key/metric_value`。分别定义可公开的来源字段，保留业务编码、月份、指标名、单位及口径，透出真实的数据行限制。空行表示在给定条件下无记录；统计为零需要实际数值。现有审计接口 `ApiResult` 约束 `rows()` 和 `provenance()` 的 Map 类型，不能直接换成强类型行再沿用原签名。先把审计实际用到的 `rowCount()/truncated()` 提为兼容接口，再迁移医生的行与来源实体，逐项核对序列化字段名、行数和审计。[业务输出](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/service/DoctorQueryResult.java) · [审计接口](../../common/platform/src/main/java/com/djzy/assistant/common/api/ApiResult.java) · [审计消费者](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/audit/DoctorAccessAuditor.java)
- 种子数据里的药占比为 `0.31`，字典单位是 `%`；仅凭这两个字段无法核实应显示为 `0.31%` 还是 `31%`。查询会读到 `rounding`，当前绩效结果只附名称、单位和依据等字段。后台还把 `scale` 展示为“精度”。应由业务确认原始量纲、展示单位、换算因子及舍入位数，服务按确定的规则给原始数值和展示值。字典中的公式、时区、派生定义要标明是说明还是本次实际计算所用的规则。验收用一条事先确认期望值的样本，从维护界面核对到聊天答案。口径未确认时只展示能证实的原始记录。[种子数值](../../deploy/migrations/V3__doctor_domain_skeleton.sql#L25) · [种子口径](../../deploy/migrations/V5__metric_dictionary_spec_fields.sql#L47) · [现行返回](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L64) · [管理界面](../../web/src/views/admin/MetricView.vue#L175)

### ④ 导出文件的调用参数、回执和权限

医生导出把 `content_base64` 声明为必填并注明由平台提供，另给可选 `sandbox_path`、`session_id`、`content_type`、`artifact_name`。通用工具的顶层参数是 `endpointCode/args`；运行时改写顶层工具 Schema 的做法不会改写 `interface_details` 返回的医生 DTO。真正调用时，有对应读取器且参数中有受支持路径，适配器才填文件内容。处理方法实际读取文件名、内容和会话，后两个说明字段 `content_type/artifact_name` 没有参与该方法的处理。[导出业务](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorExportUploadApi.java#L88) · [适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L91)

**方案与验收。** 业务收发 DTO 和“模型在本轮需要填写的字段”各有明确投影。模型传文件名和此轮可读取的授权文件引用，平台核对来源、归属和运行能力后读取字节，从可信聊天上下文填归属。缺文件时说明如何取得输入。仅开按次脚本容器不代表脚本结束后文件仍在整轮工作区，应实测两种模式；无可读文件来源的轮次说明能力不可用。接口详情列出实际允许的文件类型和 20 MiB 文件上限，回执区分工件编号、文件名、大小、下载地址及过期时间。现实现签名链接可为空，有链接时有效期 30 分钟，登记的对象保留期 7 天。限制属于医生导出，不要套用到知识库上传。运行时保留写确认、审计及已有兼容调用；迁移对外回执时把 `storage_key` 留在可信侧。验证有文件／缺文件、目录归属、超限、无签名链接、成功写入但回执未核实，以及后台 HTML 报告的独立交付路径。

### ⑤ 知识库选择与证据契约

`knowledge.libraries` 依据当前用户及库配置列出能力，`implementedCapabilities` 目前是 `configuredCapabilities` 的副本。它们不能证明“已建好索引”“当前有匹配资料”或“服务健康”。搜索省略能力时固定取 `relation`，仅开 `document` 的库会在访问核对处被拒。声明 `libraryCode ← rows[].code`、`capability ← 同一行的能力`；库说明输出配置与可执行含义，若要展示就绪状态，接入已有索引事实并标明观测时间，否则明确“就绪情况未知”。推荐模型显式选择能力；兼容旧调用时仅开一种取该项，两种都开保留并披露旧默认，零项明确不可检索。[知识库目录与执行](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L39) · [访问查询](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml)

`knowledge.search` 结果里的 UUID 和动态 `JsonNode retrieval` 会触发现行生成器的类型限制。响应应逐层描述 `status`、`evidenceStatus`、`rows`、`judgment`、`observedCount`、`entities`、`relations` 和 `retrieval`。文档分支给模型判断、实际原文片段、授权原文 URL 和确有的页码；关系分支给实体、关系、权重、全部可核实来源和关联片段编号。说明 `success/partial/no_results/source_unavailable` 与 `available/judgment_only/none/unavailable` 各自可支持的行动。仅有组件判断时可以换能力继续查；证据不足就说不知道。外层模型现在已收到安全处理后的业务正文，结构化事件只抽取部分字段，不能据此认定正文也缺这些字段。[结果装配](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L96) · [工具结果](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L329)

**验收。** 仅开文档、仅开关系、两种皆开、无权限四种库；有可靠原文、仅有判断、部分来源撤回、确无匹配、服务故障五种响应。用同一问题核对证据 ID 能否关联到原文且原文授权有效，多来源能否全部解释。后台内部文件名、workspace 和未通过权限核对的来源留在服务内。

### ⑥ Python 检索边界与完整性

PageIndex 共用 10,000 字符的原文片段预算，`observedCount` 包含目录浏览涉及的文档。LightRAG 当前关系检索参数为 `hybrid/top_k=8/chunk_top_k=8`，来源核对会为每个来源选一份支持片段。三者分别回答“浏览过什么”“本次返回什么”“能引用什么”。SDK 返回的 `metadata` 目前进入 `retrieval`，应盘点真实版本的字段，给已知业务字段定型，扩展区按版本登记可安全公开的字段、完整度与获取方式，保留下游已有的可用信息。只在组件确有事实时声明截取、总量或续取能力。PageIndex 另有一个静态可达分支，消息数组内遇非对象只返回两项，调用点解包三项。统一为具名的轨迹结果；轨迹不完整时保留仍能独立核实的证据，并将无法验证的判断标出。该分支是否在真实 SDK 流量出现过尚未验证。[PageIndex 轨迹](../../pageindex-service/app.py#L152) · [片段预算](../../pageindex-service/app.py#L410) · [LightRAG 来源](../../lightrag-service/app.py#L148) · [检索参数与回传](../../lightrag-service/app.py#L328)

**验收。** 用超过片段预算的文档、同一关系两个来源、无完整轨迹以及不同 SDK 元数据形状，逐项比较组件结果、Java 公开结果和 Agent 实际工具正文。已裁剪原文要能回到授权源文件；目录涉及的文件数不能被写成“读完的文件数”。

### ⑦ 定时计划、执行编号和时间规则

- **把创建行为和执行行为说清。** 详情声明只在本人交互聊天中管理自己的计划，经专属技能调用。查询为 READ，四个变更接口为 WRITE，当前均免二次确认。创建回执表示已保存计划，执行期另行核验可用技能与权限。创建时 `at/cron` 必须二选一；更新时它们最多给一项，省略的普通字段沿用原值。现行为 Spring 六字段 Cron、默认时区 Asia/Shanghai、默认补跑最近一期、默认启用；只给时分且今日已过会自动排到次日，明确填写过去日期会拒绝。新增显式默认、互斥、依赖及不能由模型提供的身份信息。创建与更新共享类型化回执，包括规范化后的规则、时区、下一次执行时间和状态。覆盖一次性换周期、周期换一次性、仅改时区及暂停／恢复。[接口与回执](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L58) · [实际时间规则](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L121)
- **把计划和某次执行分开。** 列表 `Plans(List<Map<String,Object>>)` 隐去字段说明。SQL 把 `outcome_unknown` 优先于时间排序，`lastRunId` 可能指较早的待核实执行。`update/delete.id` 用计划编号，`resolve.id` 用执行编号。建议用 `PlanSummary` 分别给 `planId`、按时间最近的一次执行、仍待人工核实的执行及其 `runId`，说明状态、时间格式和空值。新参数分别叫 `planId/runId`，过渡期兼容 `id`，新旧值冲突则报错。仅用户明确已经核实并要求结案时，才登记本人该次执行的结论；删除计划取消未开始的期次并保留历史。[列表 SQL](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L10) · [执行核实入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L94)
- **让回执丢失后的提示可执行。** 网页能查历史，五个模型端点只有计划列表。一次性计划已移除时，列表查无此项不能证明某次操作失败。近期可把提示准确指向已有可查范围和原聊天；完整方案复用本人历史查询，通过同一技能提供受权分页的执行记录，并区分“此次管理操作的回执”和“计划到期后的执行历史”。不能据执行历史推断某次创建必然成功；缺少可唯一关联的管理回执时继续报告未知，禁止自动重发。验收构造旧待核实、新已成功两期，以及一次性计划已结束的情况。[现有历史](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java) · [当前回执提示](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L291)

### ⑧ 接口候选、技能依赖和管理端生成

网关目录已发出 `whenToUse/whenNotToUse`，Agent 的接口摘要对象丢弃这两项；模型在读某个详情前很难用排除条件选对。程序知道接口读写和确认策略，候选描述主要写可否直调和关联技能。系统提示还按“可用接口：”拆工具说明文本，并内置部分医生筛选规则。普通技能详情给版本、正文和示例；当前可用的接口关联在另一份目录里，脚本入口和适用环境也要拼接。管理端的元数据投影省略出参和正反适用场景，话术生成技能使用该投影，管理详情只渲染请求结构。[网关投影](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L79) · [模型摘要](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L121) · [提示组合](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java#L149) · [技能详情](../../gateway/src/main/java/com/djzy/assistant/gateway/web/SkillDefinitionController.java#L44) · [管理详情](../../web/src/views/admin/ApiView.vue#L98)

**方案与验收。** 网关从同一份类型化契约生成三种用途明确的视图。选择视图含编码、名称、简短正反场景、读写、是否确认、本用户可用的直调或专属技能路径；相近接口要能在选之前区分。执行详情含业务字段及依赖、成功结果示例与错误；例子标为示意。管理预览同时展示正反场景、输入、输出、取值入口、版本与缺项，供人工和话术生成复用。管理员能看登记契约与普通用户能执行分别授权；草稿生成器不因管理员身份获得真实用户业务数据或赋权。技能详情只列当前用户获准查看的依赖及可用状态，纯说明技能依旧有效。使用结构化目录生成工具描述和提示，移除按中文标点反解析的依赖。验收用相近技能、业务服务暂时离线、撤权、专属技能、角色正常直调和技能草稿六种入口，对照模型做选择前后实际收到的内容。

### ⑨ 业务错误在各层被改写

以填错指标为例。医生方法能判定“未知指标”，HTTP 异常处理把参数和业务校验归为通用非法请求；普通业务 HTTP 400 在工具层变成 `GATEWAY_400`，无正文错误进入 AgentScope 后会显示“工具暂不可用，请稍后重试”。同样的提问可能触发重复重试，只有计划入参等特定路径已有可读提示。[医生错误映射](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/ApiErrorHandler.java#L48) · [网关工具错误](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L263) · [AgentScope 最终正文](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L246)

**方案与验收。** 定义可公开的错误类别、业务错误码、具体字段、安全说明和下一步。例如 `INVALID_METRIC` 指向 `metric_key` 的选项入口，`INVALID_SCHEDULE` 给实际可修订字段。网关保留业务端允许公开的错误字段，工具层填入模型可读正文。无权或资源不存在沿用现有对外隐藏规则，授权服务故障单独表示。只读失败、明确未发送、写入已拒绝、已发送但结果未知分别说明；最后一种引导核实，禁止自动重发。不得直接把堆栈、服务地址及原始异常拼给模型。验收比较同一个错误在 HTTP、工具返回和 **AgentScope 实际消息** 三处的含义，并验证超时写请求不会被当作安全重试。

### ⑩ 技能脚本、后台报告与长结果

| 场景与决定点 | 改造及验收 |
|---|---|
| **脚本**。`hasAttachment` 能说明有附件，模型还需要入口路径、所需参数、输出形式及本轮能否运行。技能详情带 revision，执行时重新取最新发布的附件，两次之间发新版可能导致旧说明配新脚本。执行器还限制最多 50 个字符串参数、每项最多 4000 字符及编码后总量，多类失败最后被合并。 | 发布时复用附件校验器列出实际可执行入口和解释器。作者只填程序无法推导的参数含义、顺序与输出说明。Agent 详情带本轮可用入口和程序持有的版本，执行再验授权、当前发布版本、路径和参数；版本变化先刷新并重新选参。将参数不合规、附件暂不可读、超时、已知输出截断分别说明。说明 stdout 和可交付文件的区别。验收无脚本入口的附件、禁用脚本、新版替换旧版、权限撤回、合法 `.py/.sh/.js`。沿用已决定的容器策略及暂缓的 SDK 改造。[技能与附件](../../gateway/src/main/java/com/djzy/assistant/gateway/web/SkillDefinitionController.java#L81) · [执行器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L55) |
| **后台报告**。`save_scheduled_report` 只在后台轮次装配。工具按 read 注册，实际会保存并绑定文件；文件名最多 150 字符、有字符和扩展名规则，正文非空且 UTF-8 最多 1 MiB。该次执行已绑定附件时再次保存，和运行已失效可能得到相同提示。 | 明示“写本次报告、无需二次确认”、格式、长度与字节单位，区分成功、该期已有附件、执行已失效。保留所有者及领取状态检查、聊天文件卡与既有后台交付。验收中文文本字节边界、重复保存、过期后保存，以及普通聊天不会误选后台工具。[报告工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L27) · [附件条件更新](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L163) |
| **大结果**。业务限行、检索片段裁剪、已有脚本输出被截断、AgentScope 把完整正文转存，后续行动不同。现有 `read_file` 按用户和行读取；紧凑 JSON 可能整份只有一行，取一行也可能很大。 | 响应分别说明“当前覆盖范围、源头是否完整、继续读取的方式”。只有实际转存的完整正文才附授权路径；业务确有下一页才给游标。行或片段特别长时用业务分页或按记录组织可分段的表示，保留稳定引用、已知的引用 URL 和用户隔离。验收跨节点本人回读、另一用户无法读取、业务截断时不能拿转存路径补出原本就未返回的数据。[结果映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L329) · [用户隔离回读](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java#L33) · [已有单行回读验证](../../agent-service/web/src/test/java/com/djzy/assistant/agentweb/gateway/AgentScopeEvictionPostgresTest.java) |

### ⑪ 版本、目录体积与独立故障

业务服务给静态元数据计算 `metadataVersion`。网关按服务缓存完整目录 30 秒，读取上限 1 MiB；代码对单个服务取完整快照。执行发送的是执行时网关取得的元数据版本，模型上次读到的说明尚未随调用关联。直接往每个接口内联整本动态字典会使服务快照膨胀，字典的日常变化也可能影响无关接口。[版本计算](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L172) · [网关快照](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L28) · [执行信封](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L203)

**方案与验收。** 保留签名内部调用，拆成精简服务目录与按编码读静态详情。静态详情按服务和编码缓存，并携带契约版本。动态选项独立读取和分页。用户上下文和权限留在每次调用的实时复核。Agent 关联已展示的版本。版本变更时先刷新详情，写操作确认未执行后才允许重新组参。已发出但结果未知时先核实。授权失败拒绝执行，单个接口契约不可用时提示对应接口，其他健康服务和接口继续使用。验收覆盖过期契约、字典分页、单项异常和服务离线。发布采用整套替换。

## 四、实施顺序和交付条件

| 次序 | 交付物 | 通过条件 |
|---|---|---|
| 1 · 医生链路 | 建立兼容的显式输入输出声明、字段来源与公开错误，迁移医生名单和绩效，接通动态指标选项，在绩效接口验证 Text → DSL 选列与固定主 SQL。优先解决 ①②③⑨。 | 命中别名、未收录的说法和误导性别名均按原意与口径判断，执行时校验实际编码。按需返回所选列、口径和来源，省略选列兼容旧响应，并核对数值与统计粒度。 |
| 2 · 其余业务端点 | 迁移导出、知识库和五个计划端点。保留原接口编码、公开字段和旧客户端的读取路径。落地 ④⑤⑥⑦。 | 10 个接口都有可核对的输入和成功输出，动态扩展字段有明确范围；导出来源、知识引用、计划 ID、失效回执各能走完真实链路。 |
| 3 · 同源消费和运行工具 | 统一普通聊天、后台轮次、技能详情、管理端预览与草稿生成所用的公开定义；完善脚本版本、报告和长结果说明。落地 ⑧⑩。 | 对同一身份及场景，比对候选目录、接口详情、实际调用和草稿依据。已授权结果能追溯，停用能力及时撤回。 |
| 各批贯穿 · 整套发布 | 按[部署迁移与核验清单](../../deploy/migration-checklist.md)停止旧版本的流量及投递，备份并升级数据，部署同一版本的各服务。 | 核对新环境的写确认、审计、用户及库隔离、聊天定时执行和原文 URL 后恢复流量与调度。 |

**开发前需要业务确认的事实**是已有指标对应的原始量纲与换算规则，以及历史无域指标的适用范围。现有材料不足以代替这两个判断。技术工作可先完成声明、按需发现、公开错误和有明确口径的样例。

**验收证据**应保存脱敏后的六份样本：源实体和业务规则、扫描产物、普通用户实际拿到的详情、模型实际收到的工具消息、服务真实响应、管理端生成技能使用的说明。优先离线核对，再用少量已授权的真实问题验收；本轮未新增回归用例，改造效果仍待实现后验证。
