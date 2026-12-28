# 选指标时，翻到最后一页能证明什么

[返回本轮总览](research-followup.md) · [原调用链和换词试验](research-call-chain.md) · [旧口径与旧数字](research-query-options.md#L7) · [动态字段的可选结构](research-analysis-contracts.md)

**选一个指标和列出全部可用指标，要求不同。** 模拟用户明确给出编码 `zz`，201 项都含这个关键词，完全同名的编码排在第 11 页。另一组试验全程沿用原词和正确游标，翻到末页得到 42 项，按当时字典重新查是 40 项。合并结果中多出 3 项，还漏了 1 项。

建议优先让用户点名的有效编码在第一页可见。需要证明“一个都没漏”时，再给完整清单增加能检查变化的读取方式。普通检索仍允许模型按用户原意从多个候选中选择，不按别名强制指定指标。

## 编码合法，为什么精确匹配排在最后

通过[管理服务](../../management-service/src/main/java/com/djzy/assistant/management/service/MetricAdminService.java#L33)在内存库登记 41 个启用的医生绩效指标。其中 40 项都以 `zz` 为别名，另一个的编码恰好为 `zz`。同一项内会[清理重复别名](../../management-service/src/main/java/com/djzy/assistant/management/service/MetricAdminService.java#L213)，本次跨指标重名可以保存。用真实[选项查询](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L12)和[医生选项入口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorFieldOptions.java#L29)逐页请求。

| 输入和条件 | 实际输出 |
|---|---|
| 不填关键词，或搜索 `zz`、`  ZZ  ` | 各查到 41 项。搜索的三页分别为 20、20、1 项，最后一页才是精确编码 |
| 特意让第 20 项为 `b_`，第 40 项为 `d` 加 63 个零 | 2 字符和 64 字符的两个游标均可直接续读。静态字典完整翻完 |
| 试登记 `x`、`A1`、`a-`、65 字符编码 | 4 项登记均被拒绝，同值用作游标均未通过校验 |
| 仅在定义中出现的词 | 命中 40 项 |
| 分别只存在于公式、口径说明 basis、时间基准、单位的词 | 四次各 0 项。搜索字段不等同于返回字段 |
| 128 字符的合法名称，用完整名称查询 | 命中 1 项。两边各加一个空格后请求参数过长，医生方法返回 400 |

原因是 SQL 对编码、名称、别名文本和定义做字面包含匹配，再统一按编码排序。精确编码并无额外优先级。查询长度在[公共协议](../../common/platform/src/main/java/com/djzy/assistant/common/api/EndpointCatalogProtocol.java#L22)中检查，早于[去空白和转小写](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionary.java#L37)。本轮输入是有意构造的边界，并不表示实际字典经常重名。

**字段与游标要分开看。** `metric_key`、`metricKey`、`METRIC_KEY` 和 `0` 均通过通用字段格式校验，医生方法仅接受第一个。带点的 `metrics.metric_key` 和尾部带空格的字段未通过格式校验。正常 Agent 调用还会经过[网关的选项字段清单](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L56)，不匹配时可返回契约和 `optionsError`。不能把医生方法的 400 直接当作聊天端收到的状态。

### 简单地把精确项挪到第一位会发生什么

再登记 160 项别名含 `zz` 的指标。实际 11 页的选项 JSON 共 30,065 字节，未计算每次随附的接口契约、工具说明或对话开销。精确项排第 201，按编码查询可直接找到。这个数字表示逐页查全所需的请求次数，不代表真实模型一定会盲翻 11 页。

在内存把精确项提前，再沿用原 SQL 从首屏末尾编码往后读。结果共 202 条，只有 201 个不同编码，`zz` 又出现了一次。对照中在后续候选排除已提前返回的精确项，可以恢复 201 个正确次序的编码。此对照只验证静态排序，未改接口或部署新分页算法。

## 同一个词和正确的游标也会漏项

从最初 41 项另做一次查询，以 `b_` 结束第一页。之后逐项提交管理变更，保持搜索词 `zz` 不变。

| 变更 | 沿用旧第一页继续翻页 | 从头重新查 |
|---|---|---|
| a01 改掉匹配别名，并更新定义 | 仍有旧候选和旧定义 | 不再命中 |
| 停用已返回的 a02 和游标项 b_ | 两项还在。游标仍可使用 | 两项均消失 |
| 在游标前面新增 a00 | 漏掉 | 找到 |
| 在游标后面新增 c00 | 下一页第一项就是它 | 找到 |
| 总计 | 42 项，无重复，末页 complete 为 true | 40 项 |

[查询条件](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcMetricDictionaryMapper.xml#L16)只要求新编码大于上一页最后的编码，游标本身无须仍在库中。[末页判断](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorFieldOptions.java#L36)按本次多查一条的结果计算。因此 `complete=true` 只能说明在**这次查询的起点之后**没有下一页，无法证明之前各页属于同一时点。

另一个独立对照只删除第一页较早创建的 a02。全表 `MAX(updated_at)` 在删除前后完全相同，合并得到 41 项，新查为 40 项。用最新编辑时间当作整本字典的修订号会漏掉这类删除。即使给游标加上搜索词，也只能解决换词，不能解决本次同词漏项。

## 候选和执行之间，业务服务用哪份定义

[绩效方法](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L53)先按当前域和启用状态读取指标，再通过[固定 SQL](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13)按月和编码查数。返回来源来自第一步读到的对象。试验没有要求先命中某个别名。

| 变更提交时点 | 本次实际结果 |
|---|---|
| 看到候选后，先改 a01 的别名和定义，再提交旧编码 | 仍可执行，原值 17，来源为新定义。它已不匹配原来的搜索词 |
| 提交前已停用 a02 或 b_ | 两个编码均触发业务参数异常。[入口定义](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/ApiErrorHandler.java#L56)将该异常映射为 400，原因是指标不可用 |
| 刚读完 a01 定义便停用，随后继续查事实 | 本次仍成功，返回旧定义和 17。下一次搜不到，继续执行该编码也被拒绝 |
| 刚读完旧定义，另一笔事务同时把定义和事实从“旧、17”改为“新、9”，再继续查询 | 本次组合出“旧、9”。下一次是“新、9”。旧、9 从未作为一对提交 |

最后一项用测试替身在真实字典读取返回前安排另一次提交。两张表只涉及合成数据，管理端编辑定义本身没有重算事实的功能。[当前装配](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/config/InterfaceDoctorConfig.java#L116)将两个仓储接到同一数据源，可复用 [Spring 连接管理](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/mybatis/SqlMapper.java#L16)。在 H2 用另一笔独立事务提交，再比较外层读取隔离级别，读已提交、可重复读得到旧、9，串行化得到旧、17。这个差异只适用于本次 H2 交错方式。不能据此要求 PostgreSQL 或其他目标库一律改为串行化，需在目标库核实一致读取方式。

## 每页二十项也要考虑单项大小

[网关元数据客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L49)对选项发起独立请求。[读取器](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L179)限制响应为 1 MiB。用 20 项、每项的定义都由重复汉字构成，取医生方法的真实响应序列化成 UTF-8，再直接送入该读取器。

| 每项定义长度 | 实际 JSON 字节数 | 读取结果 |
|---|---:|---|
| 100 个汉字 | 8,866 | 完整接收 |
| 17,000 个汉字 | 1,022,866 | 完整接收 |
| 18,000 个汉字 | 1,082,866 | 取消接收并报告异常 |

这三页在医生端都恰好有 20 项，均标记为结束。这里测的是选项的元数据通道，未测试普通业务结果转存。按[详情异常处理](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L75)，候选无法核实与查到空列表应分开展示。超长定义属于压力样本，未发现真实字典有这种数据。

## 哪些改造值得做

**统一方案，适合需要完整清单或稳定复算的业务。**

1. 业务服务负责排序和续读，网关继续逐次授权。分页位置覆盖接口、真实 JSON 字段、规范化关键词、匹配级别和编码。查全模式再带业务范围内的目录修订。新增、改名、别名、移域、启停和删除均在同一写事务推进相应修订。读页与修订也应一致，变化时明确提示重新读取。若必须保留开始时的清单，用业务侧可复读的短期批次，不跨聊天持有数据库事务。
2. 目录修订只说明候选可能改变。另行区分指标含义和业务数据批次。统计含义改变时换编码，或由业务服务核定计算版本及其对应的事实。已选条件含义不再成立时提示重新选择。只改别名不应让既有月报全部失效。业务端用同一查询或经实测的一致读取取得本次定义与事实。若旧数据本就缺少算法版本，事务也无法补出历史含义。
3. 对长定义，按字节和条数共同控制候选页，保留可核权的完整定义读取入口。截短时明确标记，至少要能定位并继续读下一项。不能把读失败解释成“没有这个指标”。

**小改方案，适合普通聊天选一个指标。** 保留 `interface_details` 一次取契约和候选。医生服务在首页额外提供按同一域、启用状态核实的精确编码命中，独立于原分页序列。用编码去重展示，原游标仍取原序列的末项。明确当前页范围和续查条件，换词从头开始。接口执行仍要查当前指标，解释引用本次来源。该方案会增加一次按键查询或等效 SQL 投影，不能保证全目录跨页一致。

**建议**　优先处理精确编码定位和单次查询的定义一致性。只有用户明确要求盘点、导出完整目录时，才值得维护目录修订或清单批次。若希望直接复现历史报表，应先确认真实业务库能否提供当时的指标含义和数据批次。

## 验证边界

基线 `c10dac5`。JDK 21.0.2、H2 2.3.232 PostgreSQL 兼容模式、[管理测试结构](../../management-service/src/test/resources/schema-h2.sql#L75)、内存事实表，使用实际 MyBatis 映射，管理端使用仓储提供的 H2 文本模式。大页试验单独放宽内存表的定义与审计文本列，以容纳合成长文本。仓库迁移分别使用[定义 TEXT](../../deploy/migrations/V5__metric_dictionary_spec_fields.sql#L10)和[审计 JSONB](../../deploy/migrations/V1__init_permission_session_audit.sql#L109)。8 个关键顶层类内存重编译后与加载字节一致。未测试真实库排序规则、线上并发频率、生产流量、实际模型选择率或 Token 消耗。未发起外部请求，未改业务代码。
