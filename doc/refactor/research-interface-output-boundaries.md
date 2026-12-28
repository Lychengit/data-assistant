# 业务接口的行数、响应字节和 JSON 字符串各在哪一步受限

[本轮总览](research-tool-output-limits.md) · [前轮调用链](research-call-chain.md) · [金额精度与结果格式](research-result-fidelity.md) · [大名单翻页](research-ranking-pages.md)

**有 5,001 行时，业务端只交付 5,000 行。Agent 即使把转存结果读到最后，也找不到第 5,001 行。** 反过来，单个接口响应超过 256 KiB、达到 4 MiB，在本轮隔离试验中能够完整到达 Agent。还要过 JSON 解析这一关。一个超长字段会让整份响应不可用，即使同样总长度拆成两段能够读出。

## 谁先丢掉第 5001 行

[配置](../../interface-doctor/src/main/resources/application.yml#L28)与[默认值](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/config/DoctorInterfaceProperties.java#L31)均为 5,000。本轮核对 [绩效查询](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L62)和[医生名单](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorListApi.java#L45)。两个方法都给 [MyBatis 查询](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L4)多传一行，只用它判断还有没有数据。绩效按数值降序、医生编号升序，名单按医生编号升序。

**合成样本。** 同月、同科室、同一指标，编号从 D00001 递增，前五千人的值从 5,999 逐一减到 1,000。D05001 是唯一的零值。每一组先检查绩效查询默认六列、仅数值一列、编号和数值两列，再另外查名单。

| 匹配行数 | 绩效三种选列各自返回行数 | 名单行数 | 两种接口的 truncated | 绩效最后一行数值 |
|---:|---:|---:|---|---:|
| 4,999 | 4,999 | 4,999 | false | 1,001 |
| 5,000 | 5,000 | 5,000 | false | 1,000 |
| 5,001 | 5,000 | 5,000 | true | 1,000 |

- **零值被排在结果之外。** 只有在另外已知 D05001 的前提下，再按编号和科室查询绩效，才得到一行 0.00，且 `truncated=false`。两份列表都未告诉调用方缺谁。现有两处入参都没有下一页游标。同一科室本身就可能超过上限，缩小到科室未必能取齐。
- **行数和人数要区分。** 把 D05001 换成 D00001 在另一科室的记录。名单用编号、姓名、科室三列联合去重。实测仍返回 5,000 行并标记截断，却只有 4,999 个不同编号。真实业务使用哪个人员键须由业务系统确定。
- **选列只缩短每行。** [注解保留截断与来源](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L106)，[响应处理](../../common/endpoint-catalog/src/main/java/com/djzy/assistant/common/endpoint/ResponseFieldAdvice.java#L84)在查询后选列。9 组绩效调用都保留了 `provenance` 和正确的 `truncated`。匹配 5,001 行时，Agent 给出的六列、两列、一列正文长度分别为 959,337、330,444、185,444。仅传一列能省空间，但不能据此逐人对齐两个月。

**截断标记能否出现在预览中。** [Agent 的结果整理](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L539)在 `truncated=true` 时追加 `resultCoverage`，提示本次仅返回部分数据。以 5,001 行的两列结果为例，改变合成字典里的指标定义长度，调用本机 AgentScope Java 2.1.0-beta2 的 `ToolResultPreview.create`，取首尾各 2,000 个 Java 字符单位。

| 定义长度 | 从 truncated 键起至末尾长度 | 预览有 truncated | 预览有 resultCoverage |
|---:|---:|---|---|
| 5 | 423 | 有 | 有 |
| 1,800 | 2,218 | 无 | 有 |
| 2,100 | 2,518 | 无 | 有 |
| 2,500 | 2,918 | 无 | 有 |

这四组里追加的说明都仍在末尾，不能断言模型必定看不到截断提示。反过来，预览没有 `truncated` 也不能推断业务查询完整。[工具块元数据](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L229)保存工具正文与字节数，但没有单独透传这次查询的行数和截断字段。试验没有要求真实模型读懂或遵循这些提示。

## 业务响应会被网关截到 256 KiB 吗

[ToolDescriptor 常量](../../common/platform/src/main/java/com/djzy/assistant/common/pipeline/ToolDescriptor.java#L20)仍是 256 × 1,024。仓库主代码检索未发现本链读取 `maxResultBytes()` 来裁剪响应。实际经过[网关下游客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java#L105)、[网关控制器返回正文](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L237)、[Agent 的 HTTP 客户端](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayClient.java#L111)。两端都以 UTF-8 字符串接收，控制器把下游正文装入响应。

用单个 `payload` 字段填充纯 ASCII JSON，控制**包含 JSON 外壳的总字节数**。内存传输每批投递最多 8,192 个字节给两个真实客户端所选的 JDK 接收器，再调用 [Agent 映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L320)。

| 总响应字节 | 两端客户端读回与原文对比 | Agent 工具结果 |
|---|---|---|
| 262,143、262,144、262,145 | 三组逐字一致 | OK，字段值长度均完整 |
| 1,048,575、1,048,576、1,048,577 | 三组逐字一致 | OK，字段值长度均完整 |
| 4,194,304 | 逐字一致 | OK，字段值长度完整 |

此处检验传输完整性。工具会移除内部路由字段、添加接口编码和必要说明，最终 JSON 不该按字节与原 HTTP 包直接相等。原始业务金额能否保持小数精度见[单独对照](research-result-fidelity.md)。此次没有测真实反向代理、网络超时、并发内存峰值或任意大响应。

**24,000 只决定排版。** [GatewayToolPlane](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L541)在已经整理完的紧凑 JSON 长度超过 24,000 时重新缩进。下面仍用单个文本字段，长度按 Java `String.length()`，含整理后的 `endpointCode`。本机换行方式会影响具体增量。

| 排版前 | 排版后 | 行数 |
|---:|---:|---:|
| 23,999 | 23,999 | 1 |
| 24,000 | 24,000 | 1 |
| 24,001 | 24,015 | 4 |
| 79,999 | 80,013 | 4 |
| 80,000 | 80,014 | 4 |
| 80,001 | 80,015 | 4 |

因此原来不足八万的正文经过排版可以跨过[原生转存门槛](research-analysis-context.md#何时转存完整性标志还在不在)。换行无法把某个很长的字符串字段拆成多份，也不会凭空增加业务明细。

## 接口目录与字段选项各有上限

[元数据客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L30)把目录摘要、单接口详情、一次字段选项请求都交给[限字节的接收器](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L166)。**每次下游响应分别计数**。一次 `interface_details` 所见的契约和选项可能来自两次读取，不能把这个阈值直接当作合并后工具结果的上限。

对三个入口分别提供有效 JSON 并在末尾补合法空白，每次新建客户端避免命中缓存。两档成功、超一字节失败的结果相同，超限时整次接收失败，未把残缺 JSON 当作成功返回。

| 下游响应 | 1,048,575 字节 | 1,048,576 字节 | 1,048,577 字节 | 失败时上层代码处理 |
|---|---|---|---|---|
| 接口摘要 | 成功 | 成功 | 拒收 | [该服务目录不可用](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L149)，不能据此判断用户无权限 |
| 接口详情 | 成功 | 成功 | 拒收 | [详情查询](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L37)读取失败时按服务不可用处理 |
| 字段选项 | 成功 | 成功 | 拒收 | [已有契约仍可返回](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L75)，附 `optionsError`，不能解释成没有候选 |

另有两个容易混淆的数量限制。

- [目录摘要数组](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L99)在校验每项之前先检查总项数。用一个有效条目和若干空对象模拟，5,000 项时返回一个通过核验的接口，5,001 项时全批失败，后一份只有 15,380 字节。此项只验证数组长度条件，未声称能在 1 MiB 内放入五千个真实接口。
- [医生指标选项](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorFieldOptions.java#L36)使用 [MyBatis 游标和排序](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L12)。实测 19、20 条时一次取完，21 条时首批 20，`complete=false`、`nextCursor=m20`，续查得到 m21 且 `complete=true`。这个游标只能翻指标定义，不能翻绩效数据。

## 网关已返回，为什么 Agent 仍读不到

[Agent 读 JSON](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L586)用 [ObjectMapper](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L53)读入整个对象。本次加载 Jackson 2.18.2，实际读取 `StreamReadConstraints`，最大文档长度为 −1（该项未设置正数上限），单字符串 20,000,000，嵌套深度 1,000，数字长度 1,000。以下为本项目从 Java 字符串读入的样本，不能把单字符串限制当成总响应字节数、行数或 Token 数。数字长度只核对配置，未做临界输入。

| 已收到的 HTTP 200 正文 | 读分支工具结果 |
|---|---|
| 单个 ASCII 值长度 19,999,999 或 20,000,000 | OK |
| 单个 ASCII 值长度 20,000,001 或 20,100,000 | ERROR，内部 `GATEWAY_INVALID_RESPONSE`，工具正文为空 |
| 同一数组两个 ASCII 值各 10,000,001，总正文 20,000,021 | OK |
| 根对象加嵌套数组共 999、1,000 层 | OK |
| 根对象加嵌套数组共 1,001 层 | ERROR，内部 `GATEWAY_INVALID_RESPONSE`，工具正文为空 |

单值超限样本另从 `readJson` 的内部异常核实了 `StreamReadConstraints.getMaxStringLength()`。失败发生在组装工具成功结果前，尚无可以转存的正文。即使解析成功，上表只说明已构造出项目工具结果，未证明后续日志、数据库、模型能处理同等长度。

**为什么日志可能显示完成。** [调用结果判断](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L327)先记录接口回应，再解析 JSON。用同一份 1,001 层的合成 200 响应分别进入读、写判断，检查 [EndpointAudit 附入工具的元数据](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L403)。两次 `endpointOutcome=COMPLETED`，工具两次均为 ERROR。读分支给无效响应，写分支返回 [ENDPOINT_WRITE_OUTCOME_UNKNOWN](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L419) 并要求核查，不自动重发。此处只是内存改变分支变量，未把医生查询实际改为写接口，也没有发起业务写入或检查审计数据库。

## 建议和复验标准

**统一做法。** 业务服务按当前可信身份核定范围，用固定 MyBatis 分开计算全量摘要和有限明细。摘要单列统计期间、可见范围、总人数、已返回行数、可比性与是否齐备。明细按同一批数据与稳定唯一键排序，每次续查重新核权。仅有汇总权限时不能下钻。接口选列仍从 DTO 生成契约，完整性提示与摘要作为固定返回内容。超长正文按内容结构分段，或给出持久、可复核且每次重新授权的读取入口。普通问答优先接收短摘要，明细按需展开。代价是业务侧要维护查询口径和批次，无法靠统一调大框架限制代替。

**小改。** 在现有业务响应明确标出已返回行数、是否截断及实际可用的筛选方式。在 Agent 工具元数据和用户可见状态中保留截断事实，不靠字段碰巧落在首尾预览。读响应解析失败时把已确认的长度或深度超限与一般格式错误分开，给出可执行的缩小查询建议。写响应继续保留结果待核，不因解析失败重放。目录超限应在管理或服务诊断中标出具体服务和请求类型，普通用户只见可公开说明。此法能减少误解，不能交付缺失的全量名单。

**建议顺序。** 先让已有截断和错误分类能从接口追到最终展示。要回答“所有零值医生”时，应直接在有权限的业务服务实现筛选、统计和必要分页。保留现有通用网关转发和原生转存。若以后设资源保护阈值，先测典型响应、并发、堆占用和延迟。超过可处理范围须明确失败或给出可靠续查，不把截断正文当作完整成功。

| 复验 | 通过条件 |
|---|---|
| 重放 5,001 行及跨科样本 | 当前明细不得回答“无人为零”。增加全量统计后应找回唯一零值，并分清人数与组合数 |
| 再次放大指标定义和嵌套内容 | 不论预览是否包含截断键，始终能核对本次明细范围和来源 |
| 目录、详情、选项各超过 1 MiB 一字节 | 分清哪次读取失败，能用的契约仍可见，不把故障当作空候选 |
| 单字符串和深度分别超限，另有正常接口回执 | 能区分业务已回应、解析失败、是否具备交付条件。写操作不得直接重试 |
| 真实部署环境另测 | 经过实际代理、网关、Agent、共享工作区和日志，用多用户并发核对峰值内存、超时及失败时是否仍能判断完整性 |

**证据范围。** 仓库基线 `c10dac5`，本地已编译类，JDK 21、Spring MockMvc 6.2.1、MyBatis 3.5.17、H2 2.3.232 PostgreSQL 模式、Jackson 2.18.2。绩效用内存表、实际 XML、字典替身和控制器。将实际方法与 DTO 推导的选列规则装入目录，调用真实响应处理。名单和指标选项另行调用项目方法与内存 MyBatis。两端 HTTP 客户端保留项目请求构造与 JDK 正文接收，传输由内存对象投递合成响应，网关控制器回传与详情错误处理只按源码核对。超长 JSON 直接从 Agent 客户端接收，未重复经过下游网关。未启动项目、访问网络、连接实际数据库或调用模型，未验证线上发生频率、端到端耗时及真实用户权限。
