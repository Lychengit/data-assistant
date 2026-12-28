# 选中一条原话后，等到使用时还能取到同一条吗

[第十轮总览](research-counterexamples.md) · [第九轮对话操作](research-conversation-actions.md) · [前轮定位与续读](research-reference-options.md)

**最值得先解决的是原话能否准确找回。** 一次确认续跑可以换掉运行编号。即使找对了消息编号，后续读取还可能带回其他轮次或同号的新内容。这直接影响纠错和保存个人技能。项目隔离、历史分支、收藏和建议采用哪种设计，取决于用户需要“当前还能读到的文字”还是“当时选中的那份内容”。以下均为调研，未修改业务代码。

## 定位原话与中途撤回

**05 回答纠错。** 前轮看到历史回放会重新编号。本轮把确认续跑和跨页读取分开核对，发现即便用户始终停留在原页面，仍有两处需要区分。

第一处在确认。给 [answerConfirm](../../web/src/views/ChatView.vue#L389) 一张模拟续跑票，原气泡 `id=R1` 保持不变，`runtimeTurnId` 更新为 `R1-confirm`。模拟本轮已完成，再调用[保存为技能](../../web/src/views/ChatView.vue#L131)，预填里写的是“原轮次 R1-confirm”。[原提问](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L686)带有消息所属轮次，[原文投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68)据此标记问答，并[排除确认消息](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L185)。确认后新拿到的执行编号不宜当作原提问编号。这里测了预填，未让模型根据它执行查找。

第二处在[原文定位和分页](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L117)。准备同一用户可读的三轮，R0 有 q0、a0，R1 有 q1、a1、a2，R2 有 q2、a3。通过 `PersonalHistory.history` 从另一普通聊天回查，得到下表。

| 参数 | 结果 |
|---|---|
| R1，`before=0` | R1 的三条消息，随后还有 R2 的两条 |
| R1 同时指定 R2 的 a3，`before=0` | 返回 R2 的 a3。消息编号优先 |
| R1、a2，另传 `offset=0` | 从 R0 的 q0 开始。优先使用显式的列表位置 |

上下文检索允许读到相邻消息。若用户只选中一句，不能把整页都标作他选中的原文。

**再把 R1 的回复换成长文。** R0 仍有两条消息。R1 提问占 4 个 UTF-16 代码单元，回答 a1 占 8,026 个。第一屏返回提问及回答前 7,996 个，续读位置是 `3/7996`，应当还剩 30 个。下表只比较第二次读取的第一段。右列传 `messageId=a1`、`before=0` 和 `charOffset=7996`，省去列表位置。

| 两次读取间发生的变化 | 保留原定位及两个位置 | 只按消息编号及消息内位置 |
|---|---|---|
| 无变化 | a1 原尾段 30 个 | 同左 |
| 撤回 R0，后续 R2 的回答 a2 足够长 | 取到 a2 的末 34 个，且报告没有下一页 | a1 原尾段 30 个 |
| 撤回 R0，新位置上的回答过短或已无对应消息 | 分别抛出 400 或返回空 | 均为 a1 原尾段 30 个 |
| a1 换成等长的另一段文字，编号不变 | 返回 30 个新字符 | 同左，编号和长度均未发现变化 |
| 撤回 R1 自身 | 404 | 404 |

这是在本人范围内更换测试数据。上述状态码来自方法层，[工具入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L120)还会处理异常。没有复现读取其他用户消息的情况，也没有证明生产中存在等长改写。

**统一方案。** 实时与回放都传原轮次，确认、停止继续用执行编号。纠错与引用按本人、会话、原轮次、消息、选区核对，续读再校验选中时的内容版本或服务端可验证的原文摘要值。所传编号冲突、消息已撤回或内容有变化时停止，提示重新选择。相邻上下文仍可按需读，独立标明用途。需要调整聊天事件、历史查询和输入入口。

**小改及验收。** 先让预填带稳定原轮次。单条续读省略绝对列表位置，只收目标消息的片段，无法核对版本时只提供整轮反馈。先做这一项能降低定位偏差。若要逐句纠错，应按表中全部变更重测，尤其要拒绝等长改写，不能把另一条回复的结尾拼进去。

## 项目范围先于分页

**14 项目空间。** [当前搜索](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L66)取 13 条，展示至多 12 条。[Mapper](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L220)按时间降序、会话和消息编号升序，按位置翻页。本轮在 H2 简化表上用 MyBatis 对照两种候选查询。表中模拟项目关系，按用户和会话联合限定，包含其他用户的同名会话。项目范围尚未接入实际产品。

在 P 放 AA、AB 两个会话，各有 01 至 13 号消息，时间都是 100。Q 中的 BA 有 13 条，时间 200。所有消息都命中同一关键词。全局第一页前 12 条全属于 BA，取完再筛 P 会看到空页。先限定 P 时，第一页为 AA01 至 AA12。每次从这份数据重新开始，取第一页后再做一项变化。

| 第二页前的变化 | 跳过前 12 条，第二页从何处开始 | 按上一页末项的时间、会话和消息继续 |
|---|---|---|
| 无 | AA13 | AA13 |
| 删除 AA02 | AB01，漏掉 AA13 | AA13 |
| 新增时间 101 的 AB14 | AA12，重复 | AA13，新消息需刷新 |
| BA 移入 P | BA13，随后又看到 AA01 | AA13，移入的 BA 均在旧位置之前 |
| AA 移出 P | 只剩 AB13 | AB01 |

按排序值继续时，筛选时间小于 100，或时间等于 100 且会话排在 AA 之后，或同时间同会话且消息排在 12 之后。另把已读的 AA02 时间改成 99，它到后面又出现一次。**这种翻页能减少前面增删造成的错位，无法固定已读范围。** 这是候选查询的结果，未测试生产 PostgreSQL 性能。

另用现有历史方法模拟临时聊天。S 的旧 R1 是普通轮次，随后 S 切成临时。从普通聊天 T 还能读到 S 的旧 R1，从临时 S 跨聊去读 T 得到 403。把 R1 本身标为私密后，T 回查得到 404，在 S 原地仍可读。[每轮标记](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L64)、[当前聊天跨聊限制](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L84)和[历史排除项](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L67)各有自己的生效条件。项目隔离不能只靠临时聊天开关。

**统一方案。** 需要严格隔离时，索引追平、搜索、原话回查、摘要和自动学习均先限定本人当前项目。以稳定排序值续查，位置绑定检索条件和项目范围。项目成员或会话归属变化时重查资格，范围变动就要求从头刷新。不要为了复现旧页而恢复已失权的内容。涉及会话目录、搜索 SQL、记忆和后台整理。

**小改及验收。** 只做个人整理时，项目只过滤侧栏，并明确标注历史搜索仍覆盖本人获准的聊天。先确认用户需要哪一种。若承诺严格隔离，上表移入或移出都应提示刷新，移出后再用旧链接和摘要也不能取回已经不可读的内容。单纯给侧栏加分组无法达到这个要求。

## 摘要序号和分支截止点

**15 聊天分支。** 沿用第九轮的原生内存日志，再加入连续两次摘要。按顺序写入 1 提问 q1、2 回答 a1 内容 `old`、3 摘要覆盖 q1 和 a1、4 提问 q2、5 回答 a2。先读取，再追加 6 第二份摘要覆盖第一份摘要及 q2、a2，7 同号 `run/output` 将 a1 更新为 `rewritten`。通过原生 `ThreadHistory.transcript` 生成消息，调用项目的可见投影、摘要来源展开及原文回查，目录用替身衔接。

| 传给历史读取的 seq | 写到 5 时 | 写到 7 时 |
|---|---|---|
| 2 | 404，尚无摘要来源 | 仍为 404 |
| 3、4、5 | 仅 q1、a1，正文为 old | 仍只有 q1、a1，但正文为 rewritten |
| 6、7 | 尚未写入 | 两轮，a1 为 rewritten |

随后把 R1 列为不可跨聊读，查 6 只返回第二轮且没有下一页。[摘要来源解析](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L114)取指定位置之前或当时的最近摘要并展开消息编号，[历史回查](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L110)用这些编号筛选当前可见消息。[同号内容替换](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L87)后，旧摘要仍会指到新正文。即使没有同号更新，在 5 处查询也没得到当时完整的两轮。

**统一方案。** 要求“回到第二轮结束时”就让会话服务记录已结束轮次的日志截止点。复用原生日志，只重放到该位置，再按今天的权限与撤回状态过滤。分支中的搜索、摘要展开、分页都遵守同一上界。只带入可见消息，不重放工具操作，不继承确认和凭据。代价在于记录闭合时刻、维护查询边界及重放开销。

**小改及验收。** 若只需要继续讨论，先提供“引用当前回答另开聊天”，明确不带完整前文。需要严格分支时，用上表 5 作为截止点应看到两轮且 a1 为 old。撤回第一轮再读，第一轮不可恢复，后续操作也不得重放。当前没有测跨节点真实分支。

## 发送中再次选择同文草稿

**17 问题收藏。** [输入框](../../web/src/views/ChatView.vue#L739)在等待启动回复时仍可编辑。[发送](../../web/src/views/ChatView.vue#L345)保留去掉首尾空白后的文字，拿到入场券后若输入框去掉首尾空白仍相同，就清空。用真实 Vue 方法延迟返回入场券，发出的文字始终为 `original`。

| 入场券返回前做什么 | 当前实现回票后 | 内存候选逻辑回票后 |
|---|---|---|
| 不编辑 | 清空 | 清空 |
| 输入 next | 保留 next | 保留 next |
| 换成另一句再改回 original | 清空 | 保留 original |
| 末尾补一个空格 | 清空 | 连同空格保留 |
| [个人预填](../../web/src/views/ChatView.vue#L123)再次选择同文 | 清空 | 输入框保留，标签页存储无此草稿 |
| [普通候选](../../web/src/views/ChatView.vue#L570)再次选择同文 | 清空 | 保留 original |

后两项直接调用预填函数，模拟未来的收藏入口，未断言当前页面在每种状态都能点击这些按钮。另给保存技能的预览传入 59 个英文字符、一个 🌸 和后文。现有 `slice(0,60)` 会留下半个代理项，`isWellFormed()` 为假。按码点截取时为真。预览即便显示正常也不能代替引用编号。

**统一方案。** 输入框记录编辑次数和来源，提交时记住当前会话和编辑次数。只清空该次提交后未再改动的输入。手动输入同步更新编辑次数，主动选择同文也显式更新，并按来源管理存储，避免完全依赖[文字变化监听](../../web/src/views/ChatView.vue#L629)。表中候选在内存用同步监听和主动预填分别更新次数，验证了同聊天的六组对照。建议先改这一处，收藏、澄清及个人建议可以共享。

**小改及验收。** 等待回票时暂缓替换草稿，允许用户继续键入。只限制按钮仍挡不住手动改回原文，如果不记录编辑，只有同时锁住输入才可靠，会妨碍连续输入。浏览器验收还需覆盖中文输入法、取消替换、请求失败、切换聊天和不同账号，私人预填不得留在普通草稿里。

## 建议被忽略后还能保存吗

**23 主动建议。** 仍能由有权的用户另行保存相同的步骤。因为[建议采纳](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L204)和[从聊天新建技能](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L134)是两条路径。当前技能保存接收用户要保存的名称和步骤，没有传入建议编号。[后台建议来源](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L168)可能有多处，[网页预填](../../web/src/components/PersonalItemDetail.vue#L19)只带第一处。

给建议设置修订 1，含 S/R0、S/R1、A/R2 三个来源。使用有个人技能权限的模拟用户，技能无接口依赖。核对方法返回值和交给 Mapper 的参数。

| 操作 | 实际观察 |
|---|---|
| [按编号读取建议](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L104) | 传修订 1 命中，传 2 抛出 409，省略修订也能读取 |
| 对技能建议直接调用 accept | 400，要求从聊天创建 |
| 在 T/R8 调用 saveSkill 新建 | 写入来源只有 T/R8 |
| 在 T/R9 编辑刚创建的技能 | 写入 T/R8、T/R9 |
| [忽略原建议](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L224)，模拟删除生效 | 原建议再查为 404，调用了忽略登记 |
| 有权用户再用另一名称独立保存相同步骤 | 仍向新建方法传入 T/R9 |

这里验证的是来源记录与调用边界。没有证明模型会自动保存已忽略的建议。当前来源能表示“在哪一轮下达了保存或修改指令”，不能据此推出模型核实过原建议的三处依据。

**统一方案。** 若用户明确选择“依据建议生成技能”，在聊天请求单独传建议编号及修订。生成前和[提交保存](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalEndpoints.java#L72)时复核本人、功能权限、建议状态、修订及实际引用的来源。保存时沿用现有用户锁，在短事务内完成最后核对，调用模型期间不持锁。把发起指令和核实过的原文分开记录。建议已被忽略或来源失效时停止沿用旧建议，允许本人重新提供步骤独立保存。忽略建议不自动删除已经另存的技能。

**小改及验收。** 先把操作写成“用所选原话起草”，让用户逐项核对其余来源，再按本人文字手工保存。若承诺按整条建议采纳，应选择统一方案。验证时在预填和保存之间分别忽略建议、修改修订、撤回来源和关闭跨聊权限。旧建议不能继续以已核实的名义落库，手工另存仍按当下权限检查。

## 验证边界

基线 `c10dac5`，Java 21、AgentScope 2.1.0-beta2、Mockito 5.14.2、MyBatis 3.5.17、H2 2.3.232、Node.js 22、TypeScript 5.7.3、Vue 3.5.43。内存重编七份 Java 源码，含嵌套类共 30 份字节码，与实际加载产物一致。Java 使用合成日志，目录、权限、锁和数据库按场景用替身。项目分页单独使用 H2 简表。网页从源码提取函数和监听器，网络、存储、弹窗与 DOM 使用替身。未挂载浏览器，未访问业务服务、真实数据库或模型，未验证并发事务和实际用户发生率。
