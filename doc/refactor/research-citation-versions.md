# 旧回答引用的条款，现在还适用吗

[返回本轮总览](research-workflows.md) · [09 原文定位](product-decision-options.md#09-原文定位) · [10 资料变化](product-decision-options.md#10-资料变化和多模态) · [22 业务系统](product-decision-options.md#22-业务系统嵌入) · [05 纠错](product-decision-options.md#05-回答纠错)

**建议优先处理一次检索混入两个版本的问题。** 旧链接打开的仍是原件，但页面目前无法提示它已成为历史版本。更重要的是，若检索组件返回同一份资料的新旧片段，系统又恰好在核对两条来源之间切换版本，旧版和新版都有可能通过校验。以下为隔离对照结果，未观察到真实用户事件。

## 一次检索能不能只用同一时点的来源

合成同一组资料 A 和 B，A 正在使用，B 的两项索引已就绪。给实际 `KnowledgeApi.search` 一份固定的 PageIndex 替身响应，含 A、B 各一段、两个已读取来源和一个判断。改变实际版本切换事务的提交时机，其他输入不变。

| 切换时机 | 通过的原文 | 接口状态 | 组件判断 |
|---|---|---|---|
| 本次核对全部结束后才切换 | A | `partial` | 不交付 |
| 查完 A、尚未查 B 时切换 | A 和 B | `success` | 交付 |
| 开始核对前已切换 | B | `partial` | 不交付 |

[版本切换](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeVersioning.java#L13)在同一事务里将 A 转历史、B 转当前。差异发生在读取端。[逐段核对](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L98)对每个不同编号[单独查询并缓存](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L172)。A 先通过，B 在提交后也通过。再核对组件读过哪些来源时复用两次结果，所以[判断也被保留](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L107)。三组均只查了两次。库授权前后都通过，不会识别同组版本冲突。

**统一方案。** 组件返回后，知识库服务收集正文、判断依据、图谱和支撑片段涉及的版本编号。复用[当前可检索条件](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L28)，用一条固定 MyBatis 查询按本人授权、库、能力和编号集合返回合格版本、资料组和文件名。所有判断只用本批结果。普通检索发现同组多版同时通过就拒用冲突组，相关判断也不交付。明确对比新旧的请求另走双版本核对。远程检索期间不持锁。代价是同时整理两种组件的来源集合，需验证大型图谱的规模。

在内存中仅将现有来源查询的返回列改成编号、单编号条件改成两个绑定参数。切换前只查到 A，切换后只查到 B。尚未实现整套批量授权。按 [PostgreSQL 读已提交规则](https://www.postgresql.org/docs/current/transaction-iso.html#XACT-READ-COMMITTED)，同一条普通查询采用同一快照，单纯给多条查询套默认事务仍可能看见不同提交。如果必须分批，需保证同一次核对共用一个短期一致快照。

**小范围方案。** 保留现有遍历，在交付前用一次查询重新核对本次采用的全部来源。发现变化就丢弃依赖这些来源的整批结果，说明“查询期间资料已更新，请重新查询”。接入点少，但多一次读取，也可能丢掉其他未受影响资料的答案。两种方式都只能保证核对当时的状态，打开历史引用仍需重查。

## 旧链接在什么时候还能打开

同名、等长、内容不同的两个合成文件。先让 B 缺一项索引，实际切换返回失败。补齐后成功。按原编号分别调用[来源元数据和下载](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeSourceController.java#L26)，再读取返回流，结果如下。

| 情况 | 旧 A 的读取结果 | 能得出的结论 |
|---|---|---|
| B 还未切换 | A 可读，B 被拒绝 | 上传新文件还不会替换引用 |
| B 已切换，随后登记两种历史索引清理完成 | 两个时点均读回 A 的原字节。B 自己的链接读回 B | A 已不参与当前检索。[历史索引清理](../../knowledge-service/src/main/resources/mapper/HistoricalIndexMapper.xml#L20)与原件删除是不同操作 |
| 原件存储返回空 | 元数据成功，[下载抛出异常](../../management-service/src/main/java/com/djzy/assistant/management/service/KnowledgeDocumentService.java#L122) | 元数据可读不保证原件可读 |
| 撤销库访问资格 | 再请求元数据与下载均被拒绝。撤权前已取得的流仍能读完 | 重新打开须重新授权。不能承诺撤回已经交给用户的内容 |
| 单独删除 A，分别处于处理中、清理失败和已删除 | 三种状态均拒绝，两端都走[同一不可用提示](../../management-service/src/main/java/com/djzy/assistant/management/web/ApiErrorHandler.java#L40)。B 仍可读 | 不可用不代表物理删除已完成。[整组删除](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeDeletion.java#L31)还会涉及其他版本 |

**关键差别。** A 切换前后，元数据三个字段的值完全一致，只有编号、文件名和字节数。[管理端查询](../../management-service/src/main/resources/com/djzy/assistant/management/service/KnowledgeDocumentServiceMapper.xml#L4)实际已取得版本状态，网页接口没有返回它。可先展示“回答引用的是历史版本，是否仍适用尚未核对”。沿用原编号打开 A，绝不把旧链接自动换成 B。

## 新版差异要核到哪一步

以合成条款“门诊补助标准每人每次50元。”为例。参照 [W3C 原文引用选择器](https://www.w3.org/TR/annotation-model/#text-quote-selector)，用原句和相邻文字做两轮精确匹配。这里只数命中次数，不进行模型推断。

| 新版变化 | 原句命中 | 连前后文命中 | 给用户的结果 |
|---|---:|---:|---|
| 第二条改编号为第三条 | 1 | 0 | 找到相同文字，需确认是否为原条款 |
| 保留该段，另加“非工作日不适用第二条” | 1 | 1 | 原段一致，适用范围可能改变 |
| 整段重复出现 | 2 | 2 | 位置不唯一，列出候选供核对 |
| 50 改为 80 | 0 | 0 | 未定位原句。另按条款和章节对齐后才能指出数值变化 |

**建议分两步讨论。** 先按需显示旧版状态、打开原件及查看有权访问的当前版。资料组内[版本号](../../knowledge-service/src/main/resources/mapper/KnowledgeDocumentMapper.xml#L157)按登记顺序递增，不能据此判定制度生效日期或撤销日期。若要回答“现在还能按 50 元报吗”，再做[版本对照](research-delivery-evidence.md#10-资料变化与多模态理解)，核对生效期间、适用对象和例外条款。两边都能读取才展示差异。任一侧不可读，只解释可核实范围，不利用旧摘要重新展示受限原文。OCR 和图片继续暂缓。

**纠错与业务系统。** “当时引错了”和“后来规则改了”分开处理。反馈关联原回答、来源版本和核对时间，另附本次重新核对的结果，保留原答复。医生绩效的[来源信息](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L89)有请求号、月份、指标及口径，缺少可重放的业务数据批次。若院内系统只支持按原条件重新查，入口写“按原条件查最新数据”。要显示“查看当时明细”，须由业务系统提供可定位的批次并按当前身份复核。复用的是区分原始依据和当前结果的交互，不能把请求号直接当成原始数据版本。

## 证据范围与低成本复核

使用本机 H2 2.3.232 内存库、合成表和原项目 MyBatis 映射，Spring 事务包住实际切换方法。10 份源码内存重编译的 27 个类与本地加载版本一致。授权、对象存储、PageIndex 使用替身。清理与删除直接调用相应状态更新，未运行远程清理任务。未访问真实数据库、供应商或业务服务。两版同时出现为刻意构造，尚未证明真实组件返回该组合的频率或 PostgreSQL 并发时序。

后续优先在隔离 PostgreSQL 上复核前三组时序，再反转 A、B 的返回顺序，补测只有旧来源、版本切换失败回滚、引用后撤权。验收看普通检索不会交付同组两个版本，混合判断不会保留，原件打不开时不改指另一版。先用固定组件响应即可，无需消耗模型额度。
