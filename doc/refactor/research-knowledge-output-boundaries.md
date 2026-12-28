# 知识库检索的大小限制与证据缺失

[本轮总览](research-tool-output-limits.md) · [前轮来源与摘录试验](research-source-batches.md) · [PageIndex 读取过哪一页](research-page-evidence.md) · [转存与分段读取](research-analysis-context.md#何时转存完整性标志还在不在)

**能否补回缺失内容，取决于哪一步没有把它交出来。** PageIndex 适配器在组装原文时可能已经跳过第二份资料，读完转存结果也找不回来。LightRAG 主检索只给 8 段时，项目还可能补入 120 段依据。这个样本的网关响应超过 400 KiB，Agent 的工具返回仍有全部 128 段。以下是 13 组本地隔离对照。验证到工具输出为止，未把它们发送给模型。

## PageIndex 的一万字如何分配

[Python 查询入口](../../pageindex-service/app.py#L389)在组件回答后先核对工具记录，再按引用顺序回读页面。[所有引用共用 10,000 个 Python 字符](../../pageindex-service/app.py#L412)，按原文字符数扣减。文件名、来源、组件判断和截取说明不占用这份原文字数。因此单条片段也可能超过一万字符。组件先前为回答查阅了哪些页，是[另一个环节](research-page-evidence.md#请求三页工具实际只给了两页)。

模拟每份 PDF 引用一页，轨迹反映查阅过所有资料。所有文件都通过了 Java 的有效来源检查。每份原文的首字为资料序号，末字为“止”。如下各组的 `evidenceStatus` 均为 `available`。括号内是实际交付的原文字符数，不计截取说明。

| 按引用顺序排列的页长 | 原文分配 | excerptLimited | traceComplete | Java 保留组件判断 | status |
|---|---|---|---|---|---|
| 9,999 | (9,999) | 否 | 是 | 是 | success |
| 10,000 | (10,000) | 否 | 是 | 是 | success |
| 10,001 | (10,000) | 是 | 是 | 是 | partial |
| 9,999、3 | (9,999)、(1) | 是 | 是 | 是 | partial |
| 10,000、3 | (10,000)、无 | 是 | 否 | 否 | partial |
| 10,001、3 | (10,000)、无 | 是 | 否 | 否 | partial |
| 3、10,000 | (3)、(9,997) | 是 | 是 | 是 | partial |
| 10,000、3、3 | (10,000)、无、无 | 是 | 否 | 否 | partial |

**卡点一，原文只多一个字，第二份依据就可能全部消失。** 9,999 加 3 时，第二段只剩资料序号和 [17 字的换行及裁剪提示](../../pageindex-service/app.py#L438)，返回长度 18。首段增加到 10,000 时，[下一次循环在读取第二份之前就结束](../../pageindex-service/app.py#L416)。调换两份的顺序，第二份资料的 3 个字就能全部给出。若这三个字是例外条件，模型看到的一段残文无法支持完整判断。

**卡点二，资料获准访问、引用处理完整和结论可核对是三件事。** 首段 10,000、第二段 3 的样本中，[Java](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L108) 核准了两份资料，`observedCount=2`，但只有第一份的原文与 URL。因为 Python 将轨迹标为不完整，Java 同时撤掉判断、标记来源存在缺口。[说明](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L156)同时出现“部分来源未通过核对”和达到摘录预算的提示。此处没有撤权或文件失效。只凭用户看到的通用说明无法判断是何原因，更不能承诺第二份链接已经随结果返回。反过来，单页 10,001 字仍保留判断，原文仅有前 10,000 字。不能把判断当作超出范围那句话的证据。

**卡点三，通用标记没有表达这里的裁剪。** [工具映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L533)保留 `status`、`evidenceStatus`、`excerptLimited` 等字段。它另从业务响应的 `truncated` 推导通用元数据。以上八组 `meta.truncated` 全是 `false`，有六组实际被裁剪。若报告生成只看这个通用标记，会漏掉六组。这是对候选规则的检验，未证明现有定时报告使用该规则。

## LightRAG 最多只会给八条吗

**本轮同一查询得到了 128 段原文。** [调用参数](../../lightrag-service/app.py#L343)中的 `top_k=8` 用于图检索候选，`chunk_top_k=8` 限制 SDK 主检索片段。按[项目所用 1.5.8](../../lightrag-service/requirements.txt#L1)核对 [LightRAG 发布包](https://pypi.org/project/lightrag-hku/1.5.8/)，`operate.py` 第 7062、7399 行把前者传给各自的向量查询。第 6812 行调用 `utils.py` 的 `process_chunks_unified`，后者第 7693 行按条数取前 8，随后还可能按可用 Token 再减少。实际并不保证取满 8。

返回到项目后，[graph_evidence](../../lightrag-service/app.py#L148)还会从实体与关系的追踪记录查找来源，选出对应资料的代表片段。[references](../../lightrag-service/app.py#L355)把未在主检索出现的支撑片段另行加入，按片段编号去重。Java [检查来源和证据归属](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L126)后将核准的支撑原文也放入 `rows`。一份文件内其他未选中的片段仍然可能包含关键条件，详见[同文档多片段对照](research-source-batches.md#一条关系最多会带回几段原文)。

为隔离条数和容量的关系，给原生筛选函数 12 个主候选，关闭重排，未引入分词器，单独验证数量筛选。模拟一个实体和一条关系，它们引用相同的 N 份资料，每份有一个不同的追踪片段。前 8 段与主检索相同。每段用约 890 字的合成中文，第 56 段的唯一测试标识用于核对是否丢失。这里故意给定文本长度，不代表真实索引分块的常见大小。

| 追踪来源数 N | SDK 主片段 | 项目补入 | 读追踪原文次数 | Java 返回行数 | 关系所列证据编号数 |
|---:|---:|---:|---:|---:|---:|
| 8 | 8 | 0 | 8 | 8 | 8 |
| 9 | 8 | 1 | 9 | 9 | 9 |
| 33 | 8 | 25 | 33 | 33 | 33 |
| 96 | 8 | 88 | 96 | 96 | 96 |
| 128 | 8 | 120 | 128 | 128 | 128 |

实体和关系共用本次查询的缓存，使同一片段只查一次。128 条记录仍要分别访问 128 次片段读取方法。这里数的是调用，无法据此断言真实 SQL 次数或延迟。仅调小主检索条数无法约束项目补入的总字节数，也可能降低主检索的召回质量。

## 超过 256 KiB 后还能得到什么

对五组资料各生成一份 Java 业务响应，按每段 4,096 字节输入实际 JDK 响应读取器。网关与 Agent 两处结果均与交给它们的原文逐字一致。之后调用 Agent 的解析与[成功映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L506)，逐字段核对原文列表、实体、关系、检索元数据、判断、状态及说明。

| 来源数 | Java 业务 JSON 字节 | 工具正文 Java 字符 | 工具正文 UTF-8 字节 | 超过默认 8 万字符转存门槛 |
|---:|---:|---:|---:|---|
| 8 | 26,728 | 12,478 | 26,762 | 否 |
| 9 | 30,011 | 13,981 | 30,045 | 否 |
| 33 | 108,923 | 55,157 | 113,941 | 否 |
| 96 | 316,077 | 159,298 | 330,230 | 是 |
| 128 | 421,438 | 212,339 | 440,231 | 是 |

两份超过 262,144 字节的样本都保留了中间标识、尾部、全部证据编号和来源路径。工具正文更长，是因为加入了接口编码，且[超过 24,000 字符时改用带换行和缩进的 JSON](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L542)。这个阈值只切换排版。最后一列是与[前轮实测门槛](research-analysis-context.md#何时转存完整性标志还在不在)对照，未在本实验中执行转存。真实转存还取决于共享工作区配置和写入成功。

**尚存的资源问题。** [内部检索客户端](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/InternalModelClient.java#L72)、[网关下游客户端](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpDownstreamClient.java#L105)和 [Agent 网关客户端](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayClient.java#L111)均先把对应响应读成字符串。转存在这些步骤之后。它能减少发给模型的首轮正文，无法减少之前已发生的抓取和整份反序列化。尚未实测高并发内存峰值、真实代理层限制或大响应时延，不据此承诺任意容量。

## 方案与验收顺序

**统一方案。** 建议复用原有 `knowledge.search`、来源授权和检索组件，按三个步骤接入。

1. Python 分开报告追踪是否完整、哪些引用命中但尚未交付、哪些字数达到预算。保留已核实的资料版本和实际位置。PageIndex 先收集并去重所有引用，再分配每份正文的首段。若引用太多，返回尚待取证的引用范围。不得用“至少给了一字”证明覆盖了问题所需的原文。
2. Java 沿用[检索前后核权](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L73)与[有效版本校验](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L178)。将“已读、已交付、待取原文、无法核实”分别表达。原文未核准时不泄露文档信息。LightRAG 按实体及关系验证完整依赖，首批只装有用的原文，保留证据编号和可继续查询的引用。不能因为首批较短就把部分证据冒充完整支撑。
3. 若要自动核对被省略的原文，知识库服务通过现有接口授权机制提供按引用读取能力，每次按当前用户、库、版本及片段再核权。仅在能稳定定位时提供。资料变更或撤权后停止续读。Agent 对已收到并转存的文字才用 `read_file`，对检索服务尚未交付的内容走上述原文读取。通用报告复用相同的完整性判断。该方案能控制总量，成本是来源位置维护、授权和续查处理。

**小范围方案，建议优先讨论。** 先区分达到预算、没有原文与来源失效。Java 保留现有保守的判断过滤，给出具体缺口提示，仅返回已核准的链接。报告按 `status`、`evidenceStatus`、`excerptLimited` 和本次结论实际依赖的原文共同核对。证据不够时只交付能支持的部分。LightRAG 先验证[已有批量读取能力](research-source-batches.md#一条关系最多会带回几段原文)与逐条读取结果一致，暂不改成任意截断图谱来源。小改可降低误解和重复读取，无法保证定向找回未交付的那一段，也无法限制整份大响应的峰值。

**验收。** 优先回放上表 8 种页长。另加入被跳过的资料已失效或未获权的对照，不能因为补回说明就放宽核权。然后复验 5 组 LightRAG 关系，逐项确认每个证据编号都能查到对应正文。最后另测跨节点转存和转存失败、超大响应、并发读取、重建及撤权。仅对无法在本地判明的回答质量问题使用真实模型。

## 实验范围

代码基线 `c10dac5`。Python 3.12.14，通过 AST 在内存加载两份项目 `search` 函数及原有来源核对方法，抽取的 LightRAG 原生筛选函数来自本地源码，`utils.py` 与 `operate.py` 经比对与本机 1.5.8 wheel 对应内容完全一致。页面、组件答复、查询参数容器、索引存储、授权和模型配置均用替身。未执行向量检索或 [PageIndex 0.8.3](../../pageindex-service/requirements.txt#L1) 模型推理。

Python 生成的 13 份 JSON 通过内存压缩后交给 Java 21，调用项目现有编译产物中的 [PageIndexClient](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/PageIndexClient.java#L23)、[LightRagClient](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/LightRagClient.java#L22)、[KnowledgeApi.search](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L54)。远端调用和 Mapper 用 Mockito 5.14.2 代替，业务响应采用 Jackson 2.18.2 默认序列化。在 `HttpDownstreamClient.send` 与 `GatewayClient.postJson` 内以替身 HTTP 客户端驱动项目选用的 JDK BodyHandler。两步之间按[网关控制器原样转交](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L251)的逻辑衔接，未调用整个控制器。随后按[工具使用的读取与映射顺序](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L347)反射调用实际方法。未启动服务、发送网络请求、访问业务库或付费模型。
