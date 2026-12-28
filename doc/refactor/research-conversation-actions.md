# 点击原对话、重新提问和从这里继续，分别要保留什么

[第九轮总览](research-decisions.md) · [前轮原话定位与续读](research-reference-options.md) · [方案选择表](product-decision-options.md)

**最值得先讨论的是现有的“原对话”按钮。** 在合成样本里，用户要找的回复仍在聊天里，点记忆来源却提示“找不到这条原回复”。原因是普通已完成聊天在回放时只给出展示编号，跳转时查找的是原轮次编号。这个差异还会影响知识库返回、纠错、收藏及主动建议。下文分别核对这五个议题的使用条件。

## 回答纠错（05）要指到哪一段

用相同的提问 `question` 构造两轮。原轮次记为 r1、r2。第一轮先有助手消息 a1（`before`），中间插入一条带确认元数据的用户消息，随后是助手消息 a2（`after`）。第二轮直接得到助手消息 a3（`beforeafter`）。实际调用 Java 的两种历史投影，将展示结果再交给网页的 `openSession`、`applyEvent`。

| 原始轮次 | 原文回查能分清的消息 | 网页回放后的提问和答复 | 回放编号 |
|---|---|---|---|
| r1 | q1、a1、a2 | question、beforeafter | turn-0 |
| r2 | q2、a3 | question、beforeafter | turn-1 |

- [Agent 组装用户消息](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L488)时区分确认与新提问。[原文回查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68)保留原轮次和消息编号。[历史投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L122)按列表长度给普通提问编号，确认不会创建新问题。[网页](../../web/src/lib/turn.ts#L186)把同轮文本事件追加到同一回答中。
- [聊天服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L167)会处理尚未结束的轮次和定时任务。这里测试的是普通已完成轮次，未给出活动轮次标记。进行中的轮次[另有运行编号](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L150)，[确认后](../../web/src/views/ChatView.vue#L389)还会换运行编号。不能用一个字段同时表示要停止的执行、原始提问和页面位置。

| 给网页的输入 | 实际结果 |
|---|---|
| 记忆面板选择 S 聊天、r1 轮次，调用 [showSource](../../web/src/views/ChatView.vue#L137) | 两轮都已显示，仍提示找不到原回复 |
| 用 `session=S&turn=r1` 回聊天，模拟实时链接 | 同样找不到。发起时[用本轮编号创建气泡](../../web/src/views/ChatView.vue#L362)，[查看知识库原件](../../web/src/components/TurnBlock.vue#L194)传递气泡编号，[返回聊天](../../web/src/views/KnowledgeSourceView.vue#L50)沿用它 |
| 从回放页面用 `turn=turn-0` 返回 | 定位到第一轮 |
| 对照时人为只保留第二轮输入，再用相同的 `turn-0` | 成功定位，但已经指向第二轮。只说明列表重排会改变含义，未证明实际归档或遗忘会这样改写日志 |

网页[先按运行编号、再按展示编号查找](../../web/src/views/ChatView.vue#L302)。普通已结束的两轮在回放后都没有运行编号。第二轮与第一轮文字完全相同，搜索全文也不能可靠地消除歧义。

**统一做法。** 聊天历史按原提问保留来源编号，回答再给出组成它的助手消息编号。实时展示和重新加载都能拿到同一个原提问标识。反馈整轮时用本人、会话、原轮次定位，只纠正其中一句时限制在相应的助手消息和选区。提交时重新核实归属及原文。若文字跨两条消息，明确给出两个区间或退回整轮反馈。定时报告另保留执行号。现有停止、确认和连接恢复继续使用各自执行编号。

**小改和建议。** 先在历史提问事件单独返回原轮次，记忆来源和知识库返回链接都用它。缺原编号时只打开聊天并提示无法精确定位。展示编号仍可用作页面内部列表键。先修整轮返回就能解决上述现象，逐句复核才需额外的消息映射。验收时让相同文字出现两次，加入确认续跑、刷新和跨节点回放。两条来源都须命中自己的轮次，失效时不得跳到下一条。

## 聊天分支（15）能否在当前历史上截取前半段

**只保留分叉点之前的消息编号，仍有可能带入后来的文字。** 使用[项目固定的 AgentScope 2.1.0-beta2](../../pom.xml#L34)原生 `InMemoryThreadJournalStore`，先后写入五个合成日志事件。这里刻意让一次 `run/output` 事件和前一条助手消息同号、异文，测试重放规则，不代表真实模型常这样输出。

| 读法 | 实测 |
|---|---|
| 写入 1 提问 q1、2 助手 a1 后，同时读原生 `ThreadHistory.transcript` 及项目 `SessionJournal.messages` | 两条消息，a1 为 `before` |
| 继续写 3 同号 a1 的输出 `rewritten`、4 提问 q2、5 助手 a3，重新读这两种历史 | 均为四条消息，a1 仍在原位置，正文为 `rewritten` |
| 保留第一轮 q1、a1 的编号，从最新结果取这两条 | 会取到第 3 号事件中的改写 |
| 在相同的原生日志上调用 `scanMetadata(0, 2)` | 只收到序号 1、2，a1 的文字仍为 `before` |

[项目增量还原](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L73)按消息编号组织，同号 `run/output` 会替换已有内容。已有 [thread_history 的 seq](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L110)用于按[摘要事件解析来源编号](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L114)，再过滤**当前**可见消息。直接把分叉点序号传给这个参数不等于重现当时对话。

**统一做法。** 如果确需“回到当时”，先限定用户只能选已闭合的普通轮次。服务端核定该轮完成时的日志位置，再按原生日志有限范围重放，做当前可见性过滤。分支的历史搜索、续读、摘要展开都受同一个上界约束。只有能核实来源、未撤回且仍允许跨聊使用的内容才可带入。复制确认结果、重放工具写入、继承临时凭据都不在范围内。额外成本在于确定闭合时点、限制后续搜索和处理重放开销。当前试验没有证明真实部署的所有轮次都有可靠的闭合定位。

**小改和建议。** 若只是换个问题，先做“引用选中回答另开对话”，只核实当前可见的选中内容，清楚标明未继承上下文。需要跨轮重现才做历史分支。验收严格分支时，在截止点后追加同号异文、新的用户修正和一次工具操作。不得读到后文或再次执行操作。再撤回分叉前的一条消息，旧位置也不能恢复它。

## 项目空间（14）能否靠归档或列表过滤隔离

[左栏](../../web/src/components/ChatHistory.vue#L34)把历史分为近期和归档。[会话目录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L139)仍列出归档会话，[历史检索](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L64)按会话列表追平索引，再按本人和可选的会话过滤。未点名会话时，[查询条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L204)没有归档或项目范围。读回后仍会校验归属和消息是否可见。

在记忆开启、当前为普通聊天的前提下，调用 `PersonalHistory.search`。会话目录和 Mapper 使用内存替身，各组共享同一个搜索词。

| 模拟输入 | 实际观察 |
|---|---|
| 目录含一个当前聊天和一个归档聊天，唯一命中来自归档聊天 | 两个聊天都传入索引进度核对。返回归档聊天中的 q1 |
| 前 12 个索引命中属于已经不存在的聊天，第 13 个是上面的 q1 | 首次返回空列表，`indexComplete=true`、`hasMore=true`、`nextOffset=12` |
| 用 12 续查 | 返回 q1，`hasMore=false` |
| 再将 q1 所在轮次列入排除项，保持索引命中 | 不再返回 q1 |

第 2 组是特意给出的过时命中，不能据此声称项目会留下这样的数据库记录。它还说明如果先搜本人所有项目，再从每页删掉其他项目，前几页可能没有可展示项。索引已追平和没有下一页是两个不同状态。现有[后台整理入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L104)会核对归属、学习开关和临时会话，归档本身没有承担这些职责。

**统一做法。** 有隔离要求时，服务端先限定当前用户获准搜索的项目会话，再做索引筛选和分页。仍须逐条核实原文。迁移会话后重新判断历史引用、混合摘要和学习来源。空页且仍有下一页时，在读取预算内继续，未查完则明确说明。代价是增加项目归属检查并影响历史、上下文和整理任务。

**小改和建议。** 目前先把项目作为个人整理和筛选，明确说明搜索记忆仍沿用本人范围。保留归档行为。验收严格隔离时，给项目甲和乙同样的关键词，把乙的十二条命中排在甲之前。甲仍须能定位自己的第一条，不可返回乙的文字、标题或计数。把甲的聊天移出后，用旧链接和旧摘要重新核对，不能凭原有关系继续读取。

## 问题收藏（17）从哪个预填入口接入

聊天页现有两种不同的预填交互。澄清候选[通过按钮发出文字](../../web/src/components/TurnBlock.vue#L159)，[绑定到 suggest](../../web/src/views/ChatView.vue#L720)后会[直接改写输入框](../../web/src/views/ChatView.vue#L570)。[个人面板预填](../../web/src/views/ChatView.vue#L123)会先询问，并把草稿标为仅在本次输入框中保留。[保存规则](../../web/src/views/ChatView.vue#L102)及[监听器](../../web/src/views/ChatView.vue#L629)决定切换对话后的结果。

用实际 Vue 函数和监听器，内存模拟浏览器标签页存储，依次执行以下操作。

| 操作 | 观察 |
|---|---|
| 在 T 手工输入 `draft`，再调 `suggest("chosen")` | 没有询问，输入框和 T 的草稿均变成 `chosen` |
| 接着接受个人建议替换，再手工往后加字 | 提示替换，确定后写入输入框，T 的存储项已清除。追加的编辑也没有写回标签页存储 |
| 切换 U 再回 T | 预填和追加编辑均不在输入框中，原 `chosen` 也未恢复 |
| 新手工草稿为 `duplicate`，预填完全一样的文字 | 文本没变，监听器没有因这次赋值重新执行。原存储项仍保留。切换回来显示相同文字，按普通草稿处理 |

最后一组原本就已存有同一段文字，没有观察到新增私人正文落盘。它说明不能仅通过文本变化来管理草稿来源。

**统一做法。** 收藏区区分“回到原话”和“另存问法”。前者只留原始定位并在打开时核权，后者由本人审阅后单独保存。选用收藏时先显示预览，保留现有编辑，按用户选择替换或插入。处理草稿来源的动作单独触发，不依赖文字是否变化。私人预填默认只在当前界面保留，切换时提示编辑将丢失。普通草稿不应在既未发送也未同意丢弃时被清掉。

**小改和建议。** 仅复用问法时先做“再次编辑”，使用现有确认交互，标明离开后预填不会保留。先不建跨设备收藏库。验收要覆盖取消、相同文字、编辑后切走、返回和不同账号。取消后原草稿不变。引用模式下撤回原话后不能再预填。独立问法若获准保存，应明确告知其删除与原会话分开。

## 主动建议（23）由三段对话总结，点击后能查回几段

[后台组织建议](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L168)把本批轮次加入来源，再补模型点到的早期轮次并去重。列表首项可能只是本批最前的输入，未约定代表全部依据。[详情页](../../web/src/components/PersonalItemDetail.vue#L86)可以逐个点击来源，但[在聊天中创建技能](../../web/src/components/PersonalItemDetail.vue#L19)只读取第一项。保持建议标题与正文不变，分别调用实际的 `suggestSkill`。

| 来源列表 | 预填中包含的原对话 |
|---|---|
| S/r1、S/r2、A/r3 | 仅 S/r1 |
| S/r1 | 仅 S/r1，与上一行的预填文字完全相同 |
| A/r3、S/r2、S/r1 | 仅 A/r3 |

当前[个人搜索工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L84)面向生效的偏好、工作与技能，[查询实现](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L93)会拒绝按生效条目列举建议。只从这段预填文字无法复原完整列表。模型仍可能自主搜索历史，这次未测它能否找到其他依据。

**统一做法。** 用户主动选中某条建议后，在本轮随提问单独提交建议编号和修订。服务端复用[本人记录与修订校验](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L104)，核对建议类别、功能资格和当前聊天能否跨聊回读。给 Agent 说明这是一条建议、来源数量及如何分页读取。使用已有原话回查核实相关步骤和排除条件，无需把所有建议或聊天正文加入每轮上下文。记录已改、已忽略或关键来源不可读时，不冒称完整核实。用户仍可另行说明自己希望保存的步骤。执行依赖继续按本人当前权限核对。

**小改和建议。** 先在预览中列清来源数量，允许逐一查看。若只传一处，就明确限定为“按所选原话起草”，提供切换来源的选择。涉及多次修正、要求总结整套流程时推荐统一做法。验收时让第一轮指定默认规则、第二轮增加例外、另一聊天撤销旧条件。打乱来源顺序后仍须能查到全部获准的来源。撤回一项或关闭跨聊记忆后，不得恢复已失效的原话。点击建议只预填，不自动发送或创建。

## 验证范围

基线 `c10dac5`，JDK 21.0.2、AgentScope 2.1.0-beta2、Node.js 22.13.1、Vue 3.5.43、TypeScript 5.7.3。在内存重新编译 `SessionTranscript`、`SessionJournal`、`PersonalHistory` 和 `PersonalData`，含嵌套类共 15 份字节码，与实际加载目录一致。Java 使用合成消息、原生内存日志及 Mockito 替身。网页函数从源码提取，使用真实 Vue 响应式状态、事件映射及草稿监听，路由、DOM、存储、网络与弹窗用内存替身。没有挂载完整页面，没有接入实际用户、数据库或模型。样本验证了给定输入下的行为，尚未测生产数据分布、跨节点分支、真实浏览器返回和模型采纳效果。本轮只记录方案。
