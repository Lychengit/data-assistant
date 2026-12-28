# 同一条查询，今天还能按昨天的意思解释吗

[返回本轮总览](research-choice-trials.md) · [逐项讨论](product-decision-options.md) · [第二轮工具调用](research-call-chain.md) · [多库统计试验](research-database-trials.md)

涉及 01 统计、02 交互结果、03 数字、04 常用分析、05 纠错和补充项「接口参数反馈」。编号和精度也影响 21 文件分析。这里检验三件事，保存的条件能否复用、预检能否阻止查错人、数字传到网页后还能否核对。

## 改了口径，旧数字还在

例如管理员把“就诊人次”改成“去重患者数”。同一个患者来两次，在前一种算法里算 2，在后一种里算 1。**仅改字典，查询返回的说明会变，表里的数字不会自动重算。** 在这个样本中，重新扫描接口也看不出这种变化。

对两名合成医生发起同一份请求。沿用初次扫描得到的 `metadataVersion`，每一轮另做一次目录扫描，与初始版本比较。下表按实际操作顺序记录。

```json
{"metric_key":"x1","month":"2026-08","fields":["doctor_id","metric_value"]}
```

| 操作 | 再查得到什么 | 什么发生了变化 |
|---|---|---|
| 经管理服务创建 x1，按登记日统计人次 | D2 为 20，D1 为 17 | 来源为 `visits / visit count / registration_day` |
| 只增加别名 appointments | 数字和排名不变 | 按新别名查候选由 0 项变 1 项 |
| 用刚创建时的旧编辑时间提交改动 | 管理服务抛出 `Conflict` | 旧表单不能覆盖上次修改 |
| 用最新编辑时间把同一编码改成按就诊日去重人数，同时更新公式和说明 | HTTP 200，仍是 20 和 17 | 来源变为 `persons / unique patients / visit_day`，没有对旧事实重新去重 |
| 将展示精度从 2 改为 0 | 原始数值不变 | 管理端读回 0。绩效来源没有返回 `rounding` 和 `formula` |
| 单独把 D2 的事实值从 20 更新为 13 | HTTP 200，D1 为 17，D2 为 13 | 排名倒转。此时未改字典或请求 |
| 停用 x1 | HTTP 400，`INVALID_METRIC` | 旧请求失效，别名搜索也不再命中 |
| 删除后用原编码重建最初的人次定义 | HTTP 200，D1 为 17，D2 为 13 | 原事实仍参与查询。单凭编码无法区分两次创建 |

7 次成功的管理写入均进入内存审计收集器。表中所有复查的接口版本都与初始版本相同。另起独立样本，指标换到其他业务域会被拒绝，清空事实时则返回 HTTP 200、空行集、`truncated=false`。空结果本身无法证明数据已经报齐。上述结果来自独立调用，未运行真实定时计划。

### 四个判断各自能证明什么

| 问题 | 现有判断点 | 能证明的范围 |
|---|---|---|
| 是否有人先改了这张表单 | [管理服务保存](../../management-service/src/main/java/com/djzy/assistant/management/service/MetricAdminService.java#L80)及[带时间条件的更新](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcMetricAdminRepositoryMapper.xml#L26) | 校验编辑时点。增加别名也会更新时间，以此停掉所有计划会误伤正常维护 |
| 接口输入输出有没有变 | [从方法生成契约](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L109)、[计算接口版本](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/RegisteredRouteCatalog.java#L207)、[网关复核](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L188) | 覆盖接口元数据。动态字典行、事实表内容不参加这次计算 |
| 本次按什么含义解释 | [按域查询指标](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L4)和[组装返回来源](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L53) | 使用当前可用定义。若事实表未同步变更，不能凭新说明断言旧值采用新算法 |
| 还是上次那批数据吗 | [演示表](../../deploy/migrations/V3__doctor_domain_skeleton.sql#L8)和[实际绩效查询](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13) | 按月份、编码及可选条件读现值。未绑定可重读的数据批次，按同一条件重查可能改排名 |

**统一方案**　用户选择“保存这个分析”时，保存获准的只读接口、规范化条件、时间规则和业务服务提供的口径标识。要继续查看原名单，还需业务端提供可授权回查的结果或批次引用。刷新时经过现有网关和业务范围复核，按当前定义重新执行固定 MyBatis 查询。业务端核实整批数据适用哪个定义，别名新增通常可以照常执行，计量对象、算法、单位、时间基准或时区发生实质变化则先核对。未核实前暂停受影响的对比并告诉用户变化原因。没有可复查的批次时，只提供“按原条件查最新”，明确标出取数时点。代价是业务端需维护口径与数据批次的关系，保存分析和定时交付都要识别变化。

**小范围方案**　对已有事实的编码，保留更正名称、别名与说明的入口，实质含义改变时用新编码并由业务端准备相应事实。停用旧编码，防止删除后复用。由业务负责人明确哪些改动改变含义，不能只比较说明文字。维护成本较低，无法恢复过去的完整名单。若院内报表已有固定批次，可直接使用其受权查询入口，省去平台重复保留明细的成本。

**建议**　先明确“继续看上次报告”和“按原条件查最新”两个动作。前者须能回到当时结果并重验权限，后者明确展示新的时间和口径。当前只做演示查询时采用小范围约束即可，接入真实周报再按上游能提供的批次能力选方案。

## 预检通过的请求也可能查错范围

把[实际生成的入参契约](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/AgentSchemaGenerator.java#L126)交给独立 JSON Schema 校验器，再将完全相同的参数送给 Spring MVC 的医生接口，包含 [DTO](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L96)、[选列处理](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFields.java#L67)和[异常处理](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/ApiErrorHandler.java#L42)。每次只替换或移除一个参数。这里的“接受”表示 HTTP 200，可能查不到记录。

| 20 组构造输入 | 组数 | 详细样本 |
|---|---:|---|
| 契约通过，业务接受 | 8 | 基准请求、重复选同一列、医生编号为 null、无匹配的字符串编号、空编号、空白科室、省略 fields、fields 为 null |
| 契约拒绝，业务也拒绝 | 8 | 缺指标、非法月份、普通空格指标、空选列、错误列、列中含 null、七列、未知参数 group_by。最后一项返回 403，其余返回 400 |
| 契约通过，业务拒绝 | 2 | 不存在的动态指标、全角空格 U+3000 指标。均为 400 和 `INVALID_METRIC`。空格匹配受校验器正则实现影响 |
| 契约拒绝，业务接受 | 2 | 数字 3 和布尔 true 作为医生编号。当前反序列化允许转成字符串。本次两条均未命中 D1、D2 |

**另测两个看起来相似的编号。** 将两条事实的医生编号换成 `"003"` 和 `"3"`，数值分别为 17 和 13。重复查询同一月份，观察实际返回的行。

| 传入 doctor_id | 结果 |
|---|---|
| 字符串 `"003"` | 只返回 003，值为 17 |
| 数字 `3` 或字符串 `"3"` | 只返回 3，值为 13 |
| `null`、空串或三个普通空格 | 返回两人 |
| 字符串 `"none"` | 返回空列表 |

[可选筛选的 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L17)仅在非空白时拼入编号条件。用户明确要查一人但解析失败，如果将空值发给接口，服务无法从空值区分“查全部”和“没找到这个人”。测试使用演示接口，未验证真实行权限，不能从中推断越权。对于文件分析，导入时若把 003 变成 3，再转回字符串也已丢失原编号。

**统一方案**　复用注解生成的类型、候选和返回字段契约。编号列从文件识别、名单选择到业务入参都按文本保真。模型理解用户是否要求限定医生，程序在明确限定时要求已确认的唯一标识，缺失、歧义或无法核实时保留待选状态，不自动放开范围。业务接口独立复核参数、指标和当前身份。对可纠正的错误沿工具链返回公开字段名、错误码和可选动作。引入通用预检前要核对类型转换、空值、扩展属性和动态候选，避免维护两套会互相冲突的规则。

**小范围方案**　先在医生查询中拒绝非法类型、空白编号和空白科室，约定省略可选条件表示不限，修正可定位的参数报错。对明确指定人员的请求，在未取得可信编号前不发送查询。若需要程序强制区分查询全体与查询指定人，可增加明确的范围选择，校验其与编号的组合。只改报错虽成本低，仍无法发现用户点名后模型直接省略编号的情况。建议先做这组业务约束，通用预检按重复出现的错误量决定。

## 差一分的两条记录能否区分

选用演示表 `NUMERIC(18,2)` 能容纳的边界样本 `1234567890123456.79` 与 `1234567890123456.78`。刻意放大金额检验精度，不能据此估算日常数据出错比例。[RFC 8259 第 6 节](https://www.rfc-editor.org/rfc/rfc8259#section-6)说明了不同 JSON 实现的数值精度差异，下面分别验证 Java 和网页两次读取。

| 独立核对的位置 | 观察 |
|---|---|
| 医生服务原始响应交给与 [Agent 工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L586)相同的默认 Jackson 非定型读取方式 | 两个数均变成 `1.2345678901234568E15` |
| 同样的原始响应改用 `USE_BIG_DECIMAL_FOR_FLOATS` 作对照 | 两个原值都能区分。未修改项目配置 |
| 将两个原数作为 JSON 数字交给[网页 request](../../web/src/api/http.ts#L108) | 实际解析为相同的 `1234567890123456.8`，相等比较为真 |
| 换成带引号的十进制文本 | 两个值逐字保留，编号 `"003"` 也保留 |
| 两份响应分别经过 [requestBlob](../../web/src/api/http.ts#L61) | 读回文本与各自的输入一致。若上游已经舍入，下载不能补回丢失的精度 |

网页校验另传入两个模拟 400。带 `error / message / code / field` 时，[ApiError](../../web/src/api/http.ts#L114)只得到 `error` 的文案和 `code` 及 HTTP 状态。去掉 `error` 后，文案退回“请求失败（HTTP 400）”。以后若加交互式改参，网页必须显式消费公开字段提示。现有模型工具和网页请求是两条不同路径，不能由前端试验推断模型收到什么。

**取舍**　精确计算和排序交给业务端，保留原始十进制值、单位和显示规则。结构化结果向网页提供无损十进制文本及字段类型，避免按字典序排序。Agent 在首次读取时就要保留精度。若当前只计划修工具，先做 Java 端对照并核实转存、续读与导出全过程，等引入交互表格再规定网页字段格式。仅调整网页小数位无法恢复前面丢掉的差值。

## 验证条件

- 代码基线 `c10dac5`。用 JDK 在内存重编译注册目录、契约生成、选列、管理及医生服务中抽取的 10 份 Java 源码，所得 20 个类与加载版本逐字节一致，另核对 4 份相关 MyBatis 映射与项目源码一致。
- 本机 JDK 21.0.2、MyBatis 3.5.17、H2 2.3.232 PostgreSQL 模式、Jackson 2.18.2。使用内存简化表，装配项目的管理服务、JDBC 仓库、注册目录、医生查询与 MockMvc。管理方法直接调用，未经过登录、网关签名、真实事务代理、后台计划和真实院内数据。内存表未复刻所有约束，不据此推断部署库的并发保证。
- 预检单独使用本机已有的 networknt json-schema-validator 1.5.7，按 2020-12 校验。未解释项目私有扩展，未给项目添加依赖。20 个输入只用于找差异，不是模型正确率样本。
- Node.js 22.13.1 和 TypeScript 5.7.3 在内存转译现有 HTTP 模块，替换 fetch 返回合成 Response，实际执行解析、错误及 Blob 分支。没有把未来的分析卡当成已上线界面，也未运行浏览器、文件导入器或付费模型。
