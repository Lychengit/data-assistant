# 模型设置、事件下发和网页展示的离线对照

[返回本轮总览](research-choice-trials.md) · [20 按任务选模型](product-decision-options.md#20-按任务选模型) · [13 业务评测](product-decision-options.md#13-业务评测)

**网页勾选只改变部分渲染。后端切换同一个设置，在不同适配器上发出的请求也不同。** 还需优先讨论一个展示问题。只要运行时产生特定增量事件，默认模式下的实时步骤卡也可能带有相应文本。在本轮合成样本中，关闭网页显示选项后仍能在折叠详情中找到测试标记。历史回放有另一种表现。

## 谁决定模型收到什么

1. [网页选项](../../web/src/views/ChatView.vue#L684)绑定组件本地变量，作为参数传给消息组件。[发消息](../../web/src/api/agent.ts#L50)不附这个选项。勾选本身不会改本轮模型请求。
2. 服务器[部署配置](../../agent-service/web/src/main/resources/application.yml#L74) `AGENT_THINKING_VISIBILITY` 默认 `step_card_only`。[配置装配](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/config/AgentServiceConfig.java#L419)用它决定客户端构建时的默认开关，同一配置也用于[实时事件投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/config/AgentServiceConfig.java#L550)。[聊天与定时共用的请求构造](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L912)没有在这里附加 `enableThinking`。若程序显式提供布尔属性，[提供者](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L130)优先使用它。
3. [模型准备](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L118)将该布尔值纳入[运行时缓存键](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L225)，并通过[创建上下文](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L88)交给 SDK。具体请求字段取决于[适配器](../../common/platform/src/main/java/com/djzy/assistant/common/llm/LlmAdapter.java#L27)。
4. [已保存和临时连接预览](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/llm/ConfiguredModelProvider.java#L57)都走非流式构建，并将开关传为 `false`。[技能、指标草稿](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L108)和[后台记忆整理](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L124)也使用预览构造入口。本次没有实际运行这些后台流程。对话和后台可能采用同一生效模型却有不同请求设置。

## 五种适配器的 48 次请求构造结果

在本机 JDK 21.0.2 使用项目 [AgentScope Java 2.1.0-beta2](../../pom.xml#L34) 和[同版 OpenAI 扩展](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-model-openai/2.1.0-beta2/)。通过 `javap -p -c` 核对扩展包内的五个 ModelProvider 与共用选项处理。以本地实际依赖为准。用 Mockito 提供合成配置并在交付 HTTP 之前替换 `JdkHttpTransport`，实际执行项目配置装配、`prepare`、客户端创建和 SDK 的 `Model.stream`。不生成网络请求，不使用真实密钥，传输替身只返回固定样本。

每个模型名称测六次。两次按后端默认构建，两次显式传入相反的布尔属性，两次走预览构造。各次使用同一条合成输入，无工具或额外生成参数。表中给出交到传输层的 JSON 字段 `thinking.type`。模型名仅用来选取适配代码的路径，未检查供应商是否有售或接受该型号。

| 适配器和测试名称 | 默认 `step_card_only` | 改为 `raw_reasoning` | 两种预览 |
|---|---|---|---|
| DeepSeek，deepseek-flash、deepseek-v4-pro | disabled | enabled | disabled |
| GLM，glm-4.5 | disabled | enabled | disabled |
| MiniMax，MiniMax-M3 | disabled | adaptive | disabled |
| OpenAI，gpt-4o、gpt-5 | 无此字段 | 无此字段 | 无此字段 |
| Kimi，kimi-k2.5、kimi-k3 | 无此字段 | 无此字段 | 无此字段 |

- 对比同一名称的两种常规请求，前三行只有 `thinking` 字段不同。后两行的 JSON 内容完全相同。省略字段不能证明供应商关闭了某项能力，不能将项目的布尔值直接用于推算消耗。
- 8 个名称的显式覆盖结果均等于对应开关下的常规请求。两种常规设置的缓存键均不同，包含两组请求正文不变的适配器。尚未测实例缓存开销，不建议仅凭这点改缓存。
- 常规请求均为流式。每个名称下的两种预览请求正文一致且均为非流式。实际[连通测试](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L160)还会使用短提示和独立的输出、时间限制。一次连接成功无法代替带业务工具的聊天验收。

## 实时步骤卡与历史回放的差异

使用随机占位标记代替全部受测内容。独立构造一个 SDK 增量事件和一组带同一标记的历史消息。只验证运行时已经收到该类事件或消息时的行为，未观察任何真实用户输出。

| 投影来源 | 服务端生成的字段 | 关闭网页显示选项 | 打开网页显示选项 |
|---|---|---|---|
| 实时，`step_card_only` | `type=thought`，`content` 含标记 | 1 张普通步骤卡，渲染文本含标记 2 处 | 同左 |
| 实时，`raw_reasoning` | `type=thought`，`content` 含标记 | 1 张普通步骤卡，渲染文本含标记 2 处 | 同左 |
| 历史，从已给定消息投影 | `type=think`，`reasoning` 含标记 | 0 张普通步骤卡，渲染文本无标记 | 0 张普通步骤卡，专用区域含标记 1 处 |

**决定差异的两步。** [事件翻译](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeEventTranslator.java#L67)把增量放入 `delta`。[SSE 投影](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L111)在默认模式走通用步骤方法，它把增量复制给 `content`。另一模式也把增量放在同名字段。两者都使用 `thought`。[历史投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L209)使用 `think` 和 `reasoning`。

[网页归类](../../web/src/lib/turn.ts#L105)检查类型是否含 `think` 或数据是否有 `reasoning`。`thought` 未命中，成为普通步骤卡。[消息组件](../../web/src/components/TurnBlock.vue#L212)在步骤说明和可展开的原始数据中各渲染一次。网页选项只控制专用区域。折叠不等于没有下发。历史样本关闭显示时标记仍在网页内存中的事件数据里。

**核对范围。** 把实际投影产生的三份 JSON 直接传给现有 `turn.ts`，内存编译现有 Vue 消息组件，以 Vue 服务端渲染对照六种组合。路由链接、下载、Markdown 等无关组件使用替身。[服务记录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L948)、[消息下发](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/SseEmitterBridge.java#L77)和[页面接收](../../web/src/views/ChatView.vue#L424)另按源码核对。未走完整浏览器、共享事件总线或数据库，未证明任何真实供应商对某一轮确实产生这类增量。另将配置、模型提供者、适配器枚举、轮次请求、事件翻译、实时和历史投影等 9 份 Java 源码在内存重编译，所得 20 个类与本地加载版本逐字节一致。

## 选择与验收

**统一方案。** 将“允许向模型请求什么”“哪些事件可交给客户端”“页面如何展示”分开。模型构造按用途和获准适配器确定参数。实时推送、重连和历史读取共用服务端可见字段规则。普通步骤只给进度、工具状态与可核对的结论，浏览器无需接收内部原文。保留内部运行所需数据与原始用户问答，单独核对[记录先于投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L948)和[步骤日志预览](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L128)的用途及访问资格。代价是需要同时调整配置、投影与展示，核对历史重放和多节点行为。

**小范围方案。** 若现阶段只需进度，先在实时和历史输出处一致省略相关内容，保留可公开步骤与答案，网页去掉无效选项。继续使用单一生效模型，不改模型调用方式和原生日志。代价是仍不能独立选择模型请求参数。只修网页类型匹配会遗留下发问题。建议先讨论默认可见范围，再决定是否按用途选择模型。

**低成本验收顺序。** 先用合成事件核对实时、重连、历史返回中没有不应下发的字段，另验正文、工具状态、引用和确认卡未丢。随后比较相同用途的实际请求字段，正文一样就不为这个开关安排重复付费测试。确有请求差异并获得测试预算后，再对同一组脱敏问题只改变一个选项，核对选项命中、参数、证据、工具轮数、耗时和供应商用量。测试时写操作与外发均隔离。此次没有调用付费模型，未测实际费用或选型收益。
