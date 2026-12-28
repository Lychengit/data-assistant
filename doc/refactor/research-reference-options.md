# 收藏、分支和建议如何准确指向原话

[返回本轮总览](research-choice-trials.md) · [方案选择表](product-decision-options.md) · [上轮编号及草稿核对](research-skills-quality.md#05-同一句提问在两类历史结果中的编号)

**建议把“再次编辑这句话”和“引用这条原话”分开。** 前者以用户最终发送的文字为准。后者还要能找到当时选中的那条消息，来源失效时就停止引用。两者在页面上都可以从同一个问题旁边发起。

## 前面的消息消失后，续读会到哪里

涉及 14 项目空间、15 聊天分支和 17 问题收藏。

[历史工具说明](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L76)要求保留原筛选，带回列表位置和消息内位置。[读取逻辑](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L103)每次重新过滤可见消息，再查目标编号。若同时传了列表位置，最终从该位置读取。

按顺序放入前一轮提问、目标提问 U1、同轮回答 A1、下一轮提问。U1 由 7,999 个 `a`、一个表情和“尾句”组成，A1 为 8,005 个 `b`。跨聊天传 `messageId=U1` 和 `before=0`。首屏避开表情中间的截断点，返回 `nextOffset=1`、`nextCharOffset=7999`。以下每项从这张首屏分别续读。

| 第二次读取的条件 | 调用实际方法的结果 |
|---|---|
| 可见项没变，按工具说明续读 | 首条为 U1 的表情和尾句，两段可拼回完整提问。随后还有 A1 的前 7,996 个字符 |
| 仅前一轮被撤回，保留 U1 和两个位置 | U1 移到第 0 项，原第 1 项位置现在对应 A1。读到 A1 末 6 个字符及下一轮提问，漏掉 U1 的尾句 |
| 同上，保留 U1、`before=0` 和消息内位置，省略列表位置 | 能读回 U1 尾句，依然附带 A1 |
| 撤回 U1 所在轮次，或来源会话不再归本人可读 | 保留 U1 续读，方法抛出 404 |
| 撤销记忆功能权限 | 跨聊读取方法抛出 403 |
| 保留记忆权限，清空时间等于 U1 发送时间 | 跨聊读 U1 为 404，在原聊天仍可读 |

**这次错位只涉及仍可读的消息。** [工具执行入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L120)会重新核验身份，并将上述两种异常统一转为不可用。测试在方法层模拟两次读之间的变化，未观察真实用户事故。按[遗忘流程](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L224)和[排除条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L67)，遗忘偏好或工作摘要可撤回来源，删除个人技能只清理技能及使用关联。撤回、清空记忆、删除原聊天要分别处理。

## 预填后能确定用户选了哪一条吗

涉及 17 问题收藏和 23 主动建议。

在同一聊天给两条不同问题相同的前 60 字，调用[保存技能预填](../../web/src/views/ChatView.vue#L131)、[发送](../../web/src/views/ChatView.vue#L344)和[请求构造](../../web/src/api/agent.ts#L50)，在发出网络请求前记录结果。

- 两条问题的页面编号不同，未提供 `runtimeTurnId` 时，两个请求完全相同。[普通已结束轮次回放](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L122)的提问事件只带展示轮次号。
- 有不同运行编号时，两份预填文字能区分。改写为“改为只回答本周门诊量”再发送，正文只剩修改后的 `text`。运行编号没有单独提交，[确认续跑](../../web/src/views/ChatView.vue#L389)也会更新这个编号。
- 若模型随后调用[保存个人技能](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalEndpoints.java#L72)，服务追加的[来源](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L140)取自[当前聊天登记的轮次](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalData.java#L87)。这可以追溯保存请求，单凭它无法证明用户点中了哪条历史回答。

## 待选做法

- **统一引用。** 若 14 临时选材料、17 原话书签和 23 建议需要追溯，回放时由服务端提供[原消息编号和角色](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68)。输入框单独显示可移除的引用，发送时与文字分开提交。服务端按本人、来源聊天、消息和角色复核，逐页只取这一条，按同一消息编号和字符位置续读。普通上下文浏览可保留前后文，续页校验预期消息，位置变化时重新定位或提示重读。15 分支另核对截止消息，约束搜索和摘要，截止点失效时停止，不能顺延至下一条。代价在于回放、发送和历史读取都要调整。
- **小改。** 若只想复用问法，先让用户在原问题旁编辑完整文字，沿用草稿保护和手动发送。无需存书签或读取后文，无法保证跨聊天追溯，也不能据此判定用户采纳了某条建议。19 分享给同事时只交由本人审阅的通用步骤，不能把私人聊天引用当作团队授权。若选择独立副本，需明确原文删除后副本仍留存。

**证据范围。** 基线 `c10dac5`。JDK 21 调用项目 `PersonalHistory.history`，内存替身提供会话、可见消息和排除项。四份相关 Java 源码在内存编译的 22 个类与加载文件逐字节一致。前端用 Vue、TypeScript 提取并执行上述函数，以内存替身收集请求。未挂载完整页面，未连接数据库、模型或在线服务。
