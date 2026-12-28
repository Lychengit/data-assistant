# 一次检索中哪些原文和判断会交给 Agent

[返回本轮总览](research-followup.md) · [来源查询与事务](research-source-transactions.md) · [版本切换对照](research-citation-versions.md) · [原文定位](product-decision-options.md#09-原文定位)

**建议分开判断“来源在核对时有效”和“给出的原文足以支持结论”。** 一条图谱关系可能来自同一文件的很多段，Agent 实际只看到其中一段。另一个方向，一次只查少数关系，背后也可能要核对上百份资料。按文档编号去重适合核验版本，直接用它合并原文会丢失依据。

## 一条关系最多会带回几段原文

[项目使用 LightRAG 的 PostgreSQL 存储](../../lightrag-service/app.py#L119)。[查询](../../lightrag-service/app.py#L343)设置 `top_k=8`、`chunk_top_k=8`。这些参数约束 SDK 的候选选择。SDK 1.5.8 在合并实体与关系时先登记完整片段编号，再限制图谱自身的来源列表。项目随后[按完整追踪记录另查支撑片段](../../lightrag-service/app.py#L148)，这一步可以超过 8。

在合成样本中，一个实体与一条关系共享 128 个不同的片段编号。主检索只返回第一段，只有最后一段含指定测试词。下表是项目 Python 适配函数到 Java 检索接口的结果。

| 片段来自哪里 | Python 逐条读取片段 | Java 调用来源查询 | 返回原文 | 返回实体和关系 | 原文含测试词 |
|---|---:|---:|---:|---|---|
| 1 份资料 | 128 | 1 | 1 段 | 两者都返回，`success` | 否 |
| 128 份资料 | 128 | 128 | 128 段 | 两者都返回，`success` | 是 |

两组都只读了 128 次片段，因为缓存由实体和关系共享。[每份资料优先选择已被主检索命中的片段](../../lightrag-service/app.py#L171)，没有命中时取首个可用片段。Java [检查声明来源与片段所属资料的集合是否相等](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L190)。这能防止缺少某份资料的片段，不能证明每条陈述都能从所给片段中核实。测试词只验证原文覆盖，不代表实际业务的回答准确率。

**故障时的取舍可以沿用现有实现。** [Python 校验](../../lightrag-service/app.py#L151)追踪计数、文件归属和非空内容。[Java 分别校验各实体和关系](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L125)。以下均为合成对照。

| 输入条件 | Agent 能拿到什么 |
|---|---|
| 计数不符，或追踪的第二段缺失 | 主检索的有效原文保留，依赖该记录的实体和关系移除，`partial` |
| 实体只用 A，关系同时用 A、已失效的 B | A 的原文和实体保留，关系移除，`partial` |
| 无主片段，实体和关系都依赖 A 与失效的 B | 无原文、无图谱，`source_unavailable` |
| 无主片段，两份来源都有效，追踪完整 | 补入两段支撑原文，实体和关系均保留，`success` |

**异常编号要单列。** 注入两个编号相同、正文不同的主片段，[Java 保留首条](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L102)，状态仍为 `success`。[当前 SDK](https://pypi.org/project/lightrag-hku/1.5.8/) 的 `operate.py` 第 6610–6646 行合并主片段时已跳过空编号并按编号去重，因此这只说明异常响应下的处理边界。相同编号且正文、归属完全一致时可复用。发生冲突时不宜继续把该编号用于证明关系。

## PageIndex 为什么有时保留判断，有时只留原文

[适配器](../../pageindex-service/app.py#L143)把浏览目录暴露的资料也纳入核对。读取文档信息、目录结构或具体页面，都能把索引标为已查看。之后[按回答中的引用再读页面](../../pageindex-service/app.py#L409)，[Java](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L107)要求来源可用且轨迹完整才保留判断。

| 组件输入 | 接口给 Agent 的内容 |
|---|---|
| 引用可用的 A，但浏览目录时还看到了已失效的 B | A 的原文保留，判断被移除，`partial`。只核对最终引用会漏掉 B |
| 只查过 A 的结构，回答引用 A 第 8 页，适配器随后成功取得该页正文 | 原文和判断都保留，`success`。不能据此称模型形成判断前已经读了第 8 页 |
| 回答引用未查阅的另一份有效资料，适配器能补取原文 | 原文保留，判断被移除，`partial` |
| 唯一引用页有 10,001 字 | 片段截取，判断保留，`partial`。如果还有下一条未处理的引用，则判断被移除 |
| 查阅工具记录完整，有判断但没有引用页 | `success` 与 `judgment_only` 同时出现，没有可引用原文 |

**同一页的多个位置会争用摘录额度。** 用 SDK 0.8.3 的 `_parse_citations` 解析三个合成引用。两页各 5,500 字，前两个引用指向第一页，第三个指向第二页。SDK 按文档、页、块编号和位置框去重。项目随后取整页，从页首占用[共计 10,000 字符的额度](../../pageindex-service/app.py#L412)。

| 第一页两条引用 | SDK 解析条数 | 交给 Java 的正文，不含截取提示 | 判断 |
|---|---:|---|---|
| 同一块 | 2 | 第 1 页 5,500 字，第 2 页 4,500 字 | 保留 |
| 不同块 | 3 | 第 1 页 5,500 字，又是该页开头 4,500 字，第 2 页缺失 | 移除 |

这是解析器可接受的输入，未测本地模型生成这种引用的频率。两组都返回 `partial`，只看状态无法区分少了哪一页。

## 怎么改，先验收什么

**统一做法，建议作为目标。**

1. 在组件边界保留三类信息。哪些版本影响过判断，哪些片段已经交付，哪些内容因缺失、冲突或额度没有交付。PageIndex 引用位置全部保留，按同一索引、同一页只取一次正文。LightRAG 保留每个实体和关系对片段的依赖，标明追踪数量和实际给出的数量。需要继续核实时，通过受控入口按版本、片段重新授权读取，无法稳定定位就重新检索。不能从同组新版补一段当成旧依据。
2. 在知识库服务一次核对来源。包括正文、目录暴露的版本、判断关联来源、实体、关系及支撑片段。从同一批结果重建原文和引用编号，再分别判断哪些结论能传给 Agent。单次核验不保证索引本身同时写完，组件记录不完整时继续舍弃受影响的判断。跨调用和稍后打开原件另行核实。
3. 工具返回给 Agent 时保留原文、关系及其证据编号。找到全部来源但只给出代表片段时，明确提示需要核对论断。模型引用具体数值或条件前，须有实际可对照的原文。代价是增加组件响应字段、按需读取和跨端一致性验证。

**最小改动。** 先按[本轮事务核验方案](research-source-transactions.md)批量确认版本，维持现有分项剔除和证据编号。Python 端复用现有来源校验，分批预填片段缓存。PageIndex 在计入额度前合并同页读取，缺页、页面截取或无法确认是否覆盖引用位置时明确提示。先不做新工具，在已有说明中明确图谱只提供代表片段，关键句不在时继续检索。代价是下一次检索不保证找到缺失片段。

**原生批量读取已做离线对照。** 取 [LightRAG 1.5.8](https://pypi.org/project/lightrag-hku/1.5.8/) 的 `PGKVStorage.get_by_ids`，用乱序返回的内存替身代替实际数据库。按每批 32 个编号预填当前缓存，完整组 128 次逐条读取变为 4 次批量调用，选出的支撑片段相同。再移除第 21 段，原实现读到第 21 次停止，批量预取四批后对应位置为空，两者都拒用该图谱项。32 只是试验值。不要把片段读写次数误当作延迟实测，分批也不自动保证跨批一致性。

**验收顺序。** 先复测上表与版本切换，检查返回的每个引用编号能解析到原文、失效依赖的判断已移除、无关的有效依据仍在。再用长片段观察总字节、内存峰值、数据库往返和延迟，最后才考虑付费模型回答质量测试。

**验证范围。** 用项目 Python 处理函数和合成 SDK 响应生成 JSON，在内存送入真实 [LightRagClient](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/LightRagClient.java#L22)、[PageIndexClient](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/PageIndexClient.java#L23) 及 `KnowledgeApi.search`。远程传输、授权、来源查询和 SDK 存储使用替身。观察到的是知识库接口返回，未经过网关或真实模型。依据项目固定版本 [LightRAG](../../lightrag-service/requirements.txt#L1) 和 [PageIndex](../../pageindex-service/requirements.txt#L1) 核验官方发布包摘要及源码。[PageIndex 0.8.3](https://pypi.org/project/pageindex/0.8.3/) 的 `client.py`、LightRAG 的 `operate.py` 和 `kg/postgres_impl.py` 均与本机对应源码逐字节相同。
