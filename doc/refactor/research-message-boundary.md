# 聊天实时下发、断线重连和历史回放

[返回本轮总览](research-design-checks.md) · [上轮展示差异](research-model-options.md#实时步骤卡与历史回放的差异)

**建议先统一服务端允许发给用户的内容，再单独解决断线恢复。** 同一份实时事件同时进入本机回放和跨节点总线，进入两处缓存前处理一次就能覆盖后续实时重放。历史页面与断流后的历史补发另从原始消息生成，必须采用同一套规则。换节点后，用户还可能重复看到已读正文，或等不到已经生成的答案。

## 用户收到的内容从哪里来

| 场景 | 实际执行路径 | 处理位置 |
|---|---|---|
| 正常聊天、本机续看 | [ChatService](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L938) 先投影为 SSE，随后同时写本机和总线。[本机](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/ChatSession.java#L208)按轮次及序号过滤，[发送端](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/SseEmitterBridge.java#L77)直接发事件数据 | 在 [SseProjector](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L51) 按来源和事件类型构造公开字段。避免进入通用步骤卡和日志预览 |
| 换节点续看 | [读取共享事件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/LiveTurnChannel.java#L62)，按用户、会话和轮次筛选。[接收节点](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L595)直接写自己的回放缓冲，跳过原始投影 | 新写入的公开事件可直接复用。不能假设先前缓存的事件已重新投影 |
| 打开历史、跨节点从存档补发 | [历史接口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/AgentController.java#L69)与[补发逻辑](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/CrossInstanceTurnRelay.java#L277)使用同一份历史投影。[归属校验](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L70)后从日志重建 | 在 [SessionTranscript.emitMessage](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L207) 复用公开字段规则。无需重写历史消息 |

模型检索历史走[单独的问答视图](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68)。同一组合成消息只得到提问和回答两条，未带测试标记。这个视图没有完整的工具与确认事件，直接替换网页历史会丢功能。

## 哪些处理能保留正常消息

将普通进度、携带随机标记的内部事件、工具开始、工具结果、正文、确认和结束各一条送入内存。接收节点会先补发一条用户提问，表中单独扣除。处理策略在调用点模拟，仓库未改代码。

| 处理方式 | 本机完整回放 | 跨节点完整转发 | 结果 |
|---|---|---|---|
| 当前默认配置 | 7 条，含标记 | 7 条，含标记 | 本机收到第 1 条后再续接，余下 6 条仍含标记 |
| 写入前只过滤对应内部事件 | 6 条，无标记 | 6 条，无标记 | 普通进度、两条工具事件、正文、确认、结束均保留 |
| 写入前去掉所有步骤事件 | 5 条，无标记 | 5 条，无标记 | 普通进度丢失 |
| 只过滤接收节点这一次的输出 | 未改本机缓存 | 6 条，无标记 | 同一总线再次读取仍有标记 |

单独模拟总线全空、存档已完成，兜底下发的 4 条里也有标记。按类型移除该事件后，提问、正文和结束仍在。另构造一条[自定义进度事件](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L189)，把占位标记放在多余字段。仅拦两种内部事件名称仍保留标记，只构造获准字段则保留进度且去掉标记。这个用例验证字段边界，没有证据表明现有业务正在发送这种组合。

**缓存切换。** 开发环境可在整套替换时先结束在途轮次，重启释放本机缓冲，再给临时会话事件列表使用新键空间。只隔离这一类缓存，不清理原始历史或整个 Redis，也无需保留旧读路径。[当前列表](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/bus/RedisMessageBus.java#L44)每次写入都会重新设置有效期，活跃会话不能只靠等一个过期周期。见 [Redis EXPIRE](https://redis.io/docs/latest/commands/expire/#refreshing-expires)。

## 断线后回答为什么会重复或缺失

[网页自动重连](../../web/src/lib/sse.ts#L93)会换券并新建 EventSource，[手动重连](../../web/src/views/ChatView.vue#L473)也复用已收序号。服务端[优先读取 afterSeq](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/ChatStreamController.java#L49)。[浏览器规范](https://html.spec.whatwg.org/multipage/server-sent-events.html#the-last-event-id-header)定义了同一 EventSource 重连时的标识传递，跨实例如何解释序号由项目决定。

| 合成场景 | 离线结果 | 关键判断 |
|---|---|---|
| 两段各一字的正文，收到第一段后断线 | 接回原节点，正文 2 字、进度 1 次。首次接入另一节点，正文 3 字、进度 2 次。若完整重放替换已有显示，恢复为 2 字、1 次 | [换节点分支](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L566)未传入原序号，[总线游标](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/CrossInstanceTurnRelay.java#L223)从头开始，新节点重新编号，[网页](../../web/src/lib/turn.ts#L186)继续追加 |
| 转发只读到一条进度，后续无事件，模拟存档已完成 | 完整历史读取 0 次，返回等待超时。对照组完全没读到进度时能补出存档正文 | [任一事件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/CrossInstanceTurnRelay.java#L205)都会标记已转发。[下次轮询](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/CrossInstanceTurnRelay.java#L163)只检查执行方是否失联，跳过完成状态检查。增加一张占位卡也会触发这个分支 |
| 打开已完成的历史，再向新建本地会话缓冲发送下一轮 | 历史提问、正文、结束的最大序号为 2。若订阅前新缓冲已经有进度、两段正文、结束，传 2 只拿到结束，从头读拿到 4 条 | [历史序号每轮重算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L254)。[页面](../../web/src/views/ChatView.vue#L284)仅对进行中的历史清空游标，[新提问](../../web/src/views/ChatView.vue#L361)沿用它。[本地过滤](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/ChatSession.java#L212)仅在游标大于末序号时回退 |

## 两种改法

**统一方案，推荐。** 实时与历史共用按事件类型构造公开字段的规则。保留正文、可信进度、工具状态、来源、确认、错误与结束，工具参数另按允许展示的字段处理。原始日志先于公开投影写入，其保留与访问范围需独立核对。浏览器只在同一用户、会话、运行轮次、同一编号来源内续读。新轮次不带旧游标。换节点或缓存不完整时，由服务端明确通知重建当前轮，按稳定提问标识核对并用完整投影替换。总线暂时无新事件仍低频核实完成状态，已完成再补整轮，避免仅按历史最后一轮猜测。代价是调整接流、历史、前端状态和断线处理协议。

**改动较小的方案。** 在现有两处投影分别省略内部块，限制自定义事件字段，整套替换时隔离旧缓存。新提问清空游标。换节点无法确认续传位置时，保留已有显示并提示等待，完成后按权限刷新聊天，沿用现有历史重建。能避免拼接重复，代价是此时用户看不到逐字增量，长会话重读成本较高。两种方案都不自动重新执行用户请求。

**验证范围。** JDK 21、AgentScope Java 2.1.0-beta2。内存重新编译 8 份 Java 源码，17 个类与本地加载版本一致。直接调用实际投影、会话缓冲、内存总线、跨节点转发器和网页事件处理函数。目录和轮次锁使用替身，用户与轮次不匹配的总线读取均为空。未连接模型、业务服务、数据库或 Redis，未运行真实浏览器断网、负载均衡或生产流量。以上是合成输入验证到的路径，不能据此断言用户实际遇到过这些现象。后续验收还需覆盖总线裁剪、确认续跑、定时任务插入、发送后立即断线及切换节点。
