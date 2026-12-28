# XMind 四个节点显示相同，Agent 能知道引用的是哪一个吗

[第九轮总览](research-decisions.md) · [PageIndex 读取时点](research-page-evidence.md) · [LightRAG 片段](research-relation-evidence.md) · [09 原文定位](product-decision-options.md#09-原文定位) · [10 资料变化](product-decision-options.md#10-资料变化和多模态)

**原解析结果可以保留节点身份，两个索引的可检索文字却可能完全一样。** 即使拿到整段原文，也不一定能精确指到某一幅画布、某一个节点。最省事的改进是复用解析时已经知道的位置，避免根据检索后的字符串猜测。

## 四条出处为什么会显示成同一句

做一份内存 XMind 压缩包，两个画布同名 `Rules`，根节点都叫 `Method`。四个目标节点都写同一句备注 `Limit 10`。实调 [XmindParser.parse](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/XmindParser.java#L22)，将解析结果分别交给 [RelationIndexing.render](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/RelationIndexing.java#L139) 和 [xmind_tree、save_tree](../../pageindex-service/structured_index.py#L17)。结果如下。

| 原画布、节点 | 原始层级数组，省略共同根 | 原始分组 | PageIndex 内部分段 | 两种检索输入中的可见路径 |
|---|---|---|---:|---|
| s1、p1 | `["Alpha / Dose"]` | attached | 3 | Method / Alpha / Dose |
| s1、p3 | `["Alpha", "Dose"]` | attached | 5 | Method / Alpha / Dose |
| s1、p4 | `["Alpha / Dose"]` | detached | 11 | Method / Alpha / Dose |
| s2、p9 | `["Alpha / Dose"]` | attached | 14 | Method / Alpha / Dose |

- Java 的[解析输出](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/XmindParser.java#L54)仍含画布、路径数组、父编号、子节点分组与原节点属性。普通标题中的斜杠也会出现在文本里，不能在后续按斜杠切回原层级。
- 在这四条中，只看拼接的路径有 1 种，按真实层级有 2 种，再加分组有 3 种，加画布编号才有 4 种。另两个同一画布的兄弟节点 `same1` 与 `same2` 连标题、分组、备注都相同，调换顺序后生成的 PageIndex 树和页集合完全相同。
- 只改两个原节点 ID，Java 解析 JSON 改变，送去关系索引的文本不变，生成的 PageIndex 树和页集合也不变。在相同内容下不能把两者的内部编号反推为原节点 ID。
- 样本刻意包含一个缺 ID 的节点和两个同画布重号节点。项目解析了 12 个节点，按画布与非空唯一节点编号能唯一定位其中 9 个。不能假设所有导入文件都具有唯一 ID。此处说明解析器面对该输入的行为，没有统计真实 XMind 导出文件出现这些情况的比例。

## 节点的结束位置为何包含子节点

[编码函数](../../pageindex-service/structured_index.py#L58)先把当前标题和备注按 4,000 个字符分段，再递归编码子节点，最后填写 `end_index`。样本中父节点 `Method / Alpha` 的范围为 4 至 5，其中第 5 段实际属于子节点 `Dose`。根据父范围取回所有文字会把子节点备注算到父节点上。

给父节点加长备注，在 3,979 个普通字符之后放 `Exception for trainees applies.`。重新运行得到以下结果。

| 内部分段 | 实际内容 |
|---|---|
| 4 | 总长 4,000，结尾为 `Excep` |
| 5 | `tion for trainees applies.`，长 26 |
| 6 | 子节点路径及 `Limit 10` |

父范围此时为 4 至 6，自身只有 4 至 5。若用户要核对父节点的例外，必须能继续读第 5 段。仅根据父范围把第 6 段一起拼进同一句会混入另一节点。内部段号可以帮助程序取数。当前[交付逻辑](../../pageindex-service/app.py#L442)仅向 PDF 暴露实际页号，这条规则应保留。

## 旧答案能否跟随新版自动变化

| 变化 | 用户实际需要 | 可以作出的判断 |
|---|---|---|
| 同版本、同一次建索引，检索落到第 5 段 | 核对当时的出处 | 用本次建索引时记录的节点自身范围取回相邻文字，明确是续文还是子节点 |
| 同一资料重建，内部分段整体移动 | 打开旧回答中的依据 | 回到已授权的旧版原件及原摘录。不能把旧段号套到新索引 |
| 新版只改节点 ID | 对照文字有无变化 | 可列为文字相同的候选，不直接认定是同一业务条款 |
| 同编号移动到另一分组或父节点，备注不变 | 判断适用条件有无变化 | 先比较祖先、画布、分组和条款上下文，再由模型结合两版原文解释，不能只看备注 |
| 两个候选同文且无法消除歧义 | 知道原判断来自哪里 | 明确存在多个位置，按当前权限给候选或只给原件。不自动选第一个 |

## 怎样接入当前项目

**统一方案。** 09 在知识库服务保留按资料版本和索引批次区分的位置。原解析结果继续使用现有结构。PageIndex 在递归进入子节点之前记录自身末段，另保留整棵子树的末段。该批次的每段能关联到原画布、原节点、路径数组及节点自身的文字区间。LightRAG 在生成输入文字时保留各节点贡献的区间，只有能验证分块与原始文本区间对应时才声称精确定位。复用各组件原生检索，位置与原件授权按[当前库和能力](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L21)以及[实际版本状态](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L172)复核。

- 有唯一 ID 时可作为原版本内的位置。缺失或重复时，解析产物中的画布序号、节点序号只在这份产物内有效。检索已丢掉对应关系时，序号也无法凭空恢复。
- 10 做版本对照时，旧版与新版都须可授权复查。优先展示原条款、祖先条件与新版候选的实际差异。跨版匹配存在歧义时保留候选，避免直接宣称条款删除或仍有效。
- 代价是维护每个索引批次的位置对应关系、重建与清理时机。需覆盖跨节点、原件删除、撤权、重号、同名及多段续读。不需要把 ID 作为正文反复送给模型。

**小范围方案。** 继续返回原件与摘录，展示可核对的完整路径和画布。匹配多个节点时只显示“有多处相同文字，未定位到唯一节点”。优先在 PageIndex 的结构化分段上记录自身起止位置。LightRAG 暂时只返回可证明的文件或片段级出处。保留现有授权与来源入口，不承诺自动对照所有版本或唤起客户端跳转到具体节点。

**建议和验收。** 推荐先做 09 的位置保留，按两个组件各自能验证的精度交付。验收时四个目标节点不能被合并成唯一出处，父节点续读须拼出完整例外且不混入子节点。10 先比较用户点名的条款，再决定是否需要整份导图的版本对照。图片、附件内容识别和 OCR 仍按原决定暂缓。

**范围。** `c10dac5`，JDK 21 和 Python 3.12.14。Java 使用内存 ZIP、真实解析和渲染方法，对象读取由内存替身提供。Python 直接使用项目的结构转换与编码函数，用内存替身接收交给 DocStore 的树和分段。未启动 PageIndex 或 LightRAG 索引服务，未测试真实文件的召回、原生客户端跳转或模型解释。
