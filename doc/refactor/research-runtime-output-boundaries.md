# 工具显示成功后，会话为什么还可能无法继续

[专项总览与处理顺序](research-tool-output-limits.md) · [转存与上下文的前轮实测](research-analysis-context.md) · [写入失败对照](research-result-fidelity.md#工作区写不进去时模型收到什么)

**决定本轮能否结束的还有会话日志。** 隔离试验中，工具成功交回 7,600,000 字节，原生转存也写出了结果。AgentScope 准备下一次模型请求时，日志缓冲区超限。再打开此会话，读日志又碰到另一道单字符串限制。用户可能看到工具已经执行，却没收到最终回答。这里复现到项目运行时和历史投影，未认定任何实际用户已遭遇该故障。

## 哪一步先保存了全文

1. [PlatformToolAdapter.toBlock](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L198)把文字放进工具结果块。[同类的 metadata](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L229)还会登记 `content` 原文和 UTF-8 字节数。工具状态取自平台返回值。工具完成时，下一次推理尚未完成。
2. [项目运行时](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L257)使用原生事件日志。SDK 记录工具结果、准备模型请求等环节都可能追加事件。核对 [AgentScope core 2.1.0-beta2](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-core/2.1.0-beta2/) 的 `InvocationRecorder.append`，将待追加载荷序列化成 JSON，取 UTF-8 字节数，加上本次尚未落定的 `pendingBytes`。合计大于 16,777,216 时抛出 `Thread pending buffer exhausted`。这是 **16 MiB 待写事件预算**，无法换算成一条业务响应的固定上限。
3. [共享工作区与原生转存](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L285)启用后，大文本在模型推理之前有机会换成路径和预览。此时工具结果已构造。实测预览变短后，事件里的 `metadata.content` 还可以保留完整原文。转存之前和之后都观察到过日志缓冲区超限。
4. [会话日志](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/ConversationJournalStore.java#L16)和[转存工作区](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/PlatformWorkspaceStore.java#L42)用不同命名空间，底层都使用原生 JDBC 存储。[聊天历史](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L76)通过 [SessionJournal.messages](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L65)恢复。只确认转存键存在，无法保证日志还能打开。这里的 400 万字符[缓存预算](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L43)只影响是否缓存，超出后方法仍返回消息。

## 用同一份输出核对本轮、回放和下一问

固定一个只读合成工具。第一次模拟模型请求只要求调用它，下一次只需回复一条固定短句。每组用新会话，不把前一组的内容带入。表中原始长度指工具产出的正文，不含 HTTP 外壳。正文为相同 ASCII 字母，最后一行改用中文。开启共享结果路由和 JDBC 日志。

| 原始正文 | 工具成功事件 | 工作区已有结果 | 当轮第二次模型调用 | 读取本次历史 |
|---|---|---|---|---|
| 600,000 字节 | 有 | 有 | 进入，正常结束 | 成功，工具正文为预览 |
| 4,000,000、5,000,000 字节 | 有 | 有 | 均进入，正常结束 | 都能回放 |
| 5,800,000、6,000,000 字节 | 有 | 有 | 准备下一次请求时失败 | 能回放提问、工具选择与结果，缺最终回答 |
| 7,600,000 字节 | 有 | 有 | 准备下一次请求时失败 | 读取日志的单个字符串超长，回放失败 |
| 8,400,000、11,000,000 字节 | 未收到 | 未发现 | 记录工具阶段已失败 | 能读提问和工具选择，未见结果 |
| 2,000,000 个“中”，6,000,000 字节 | 有 | 有 | 准备下一次请求时失败 | 工具正文为预览，原始元数据仍有 200 万个汉字 |

最后三类失败的当轮根因都是日志缓冲区超限。6,000,000 与 7,600,000 的调用栈在 `InvocationRecorder.prepareModel` 期间进入 `append`，8,400,000 在 `record` 期间进入。没有将后续错误统称为模型超时。表中样本点用于复现，不能拿 5,000,000 当作安全额度。还要考虑 JSON 转义、元数据、此前待写事件、不同类型的工具和历史内容。

**下一问的区别。** 对同一用户同一会话再发一句短问题，不要求再次调用工具。观察到以下三种不同后果。

- 6,000,000 字节组下一问能结束，第一问没有自动补发答案。
- 7,600,000 字节组重新读历史和继续提问均出现 `StreamConstraintsException`。H2 中该会话日志命名空间最长一条 `value_json` 约 2,027 万字符，转存工作区对应行仅约 760 万字符。报错位置在读取日志，未证明转存键损坏。
- 8,400,000 字节组下一问出现 `Explicit reconciliation required for unknown tool outcomes`，指出前次工具调用编号。原始试验工具是只读工具。这个提示本身无法证明真实业务操作有没有生效。遇到写操作务必先核实业务回执及已发生的效果，禁止因为没有最终回答就再次提交。

**表里到底存了多少。** 单轮 5,000,000 字节样本中，工作区的一行 `value_json` 约 500 万字符，会话日志 16 行合计约 4,009 万字符。这里汇总的是 H2 中 JSON 文本的字符长度。不能按这个比值估算 PostgreSQL 实际占用、JVM 内存、网络流量或模型计费。

## 页面上的大小为何会变化

[实时事件](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeEventTranslator.java#L60)接收工具元数据，[SSE 投影](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L65)使用其中的 `resultSize`。历史回放的[结果事件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L223)会[重新计算可见正文的字节数](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L240)。[前端](../../web/src/lib/turn.ts#L135)统一显示“结果 N 字节”。

在一次 600,000 字节试验中，实时结果事件为 600,000，历史投影为 4,301，原始元数据仍为 600,000。另一次路径长度稍有差异，预览大小也跟着变化。回放时显示得更小，单凭这个数字无法判定原文丢失。

建议把原始正文大小、当前展示量、业务是否完整和能否续读分开。现有[事件落表](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcAgentEventFactWriter.java#L131)将工具事件载荷写入步骤记录，[工具调用大小](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/JdbcAgentEventFactWriter.java#L175)又会优先查看 `data`、再看 `content`。改成短引用时应把真实测得的大小显式传到记录和回放，避免把 97 字节的引用当作原始数据大小。本轮没有接通审计落库或浏览器。

## 八万字符到底按什么算

[应用配置](../../agent-service/web/src/main/resources/application.yml#L94)的默认工作区为 `none`，[本机 Windows 启动脚本](../../deploy/local-windows/start-local.ps1#L371)指定 `jdbc`。开启整轮沙箱时还需[保留共享前缀](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L285)。条件不满足时项目关闭自动转存，也不注册 [read_file](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L330)。这是配置与试验结论，未检查当前运行实例的环境变量。

在 [harness 2.1.0-beta2](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.1.0-beta2/) 中，`ToolResultEvictionMiddleware` 以每个工具结果的 Java 字符串长度判断。超过 80,000 才尝试转存。普通单文本结果预览首尾各 2,000 个 UTF-16 代码单元，另加路径和说明。该长度不是字节、Unicode 码点或 Token 数。以下是直接调用原生中间件与 JDBC 工作区的结果。

| 输入 | UTF-8 字节 | Java 长度 | 传给下一步的文本长度 | 用平台读取器每段 8,000 码点核对全文 |
|---|---:|---:|---:|---|
| ASCII 79,999 或 80,000 | 分别同左 | 分别同左 | 原样 | 无路径 |
| ASCII 80,001 | 80,001 | 80,001 | 4,274 | 11 段，一致 |
| 80,000 个“中” | 240,000 | 80,000 | 80,000 | 无路径 |
| 80,001 个“中” | 240,003 | 80,001 | 4,274 | 11 段，一致 |
| 40,000 个 🌹 | 160,000 | 80,000 | 80,000 | 无路径 |
| 上一项加一个 x | 160,001 | 80,001 | 4,274 | 6 段，一致 |
| ASCII 600,000 | 600,000 | 600,000 | 4,275 | 75 段，一致 |

同一次中间件处理放入多条结果。两条各 60,000 时全部保留，共 120,000。放入 79,999、80,000、80,001 时只转存最后一条，共保留 164,275。两条各 80,001 时均转存，共 8,552。**按条判断无法保证整次模型请求落在预算内。** 这只测了中间件输出，后续可能发生压缩或上下文超限。

另构造两处表情横跨首尾预览的切点，预览经 UTF-8 编解码再比较与原预览不相等，存下的全文仍与输入一致。预览用于导航。精确引用应回读原文。对包含 CRLF、空白、换行、转义和分页边界表情的三份独立文本，按平台读取器的进度拼接，12、14、11 段分别与输入逐字一致。

**全文究竟会不会进模型。** [此前故障注入](research-result-fidelity.md#工作区写不进去时模型收到什么)中，写入连续失败时 81,013 字符进入了模拟模型。此次用未启用共享工作区的 600,000 字节样本，工具已成功，但下一次推理前抛出 `ContextBudgetExceededException`，该次估算 241,040、预算 64,000。模型配置、历史长度会影响结果。不能从转存失败推断一定已经请求供应商或产生费用。

## 分段读取为什么也会碰到整条限制

[SharedResultReader](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java#L67)先调用 `storage.read`，再按码点切段。默认 4,000，最大 8,000。省略行数或传 0 选到文末。续读同一范围时保持路径和行范围不变，使用 `next_char_offset` 直到空值。实测默认第一次位置为 4,000，指定 8,001 被拒。[工作区键定位](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/CanonicalWorkspaceStore.java#L44)和原生 JDBC 读取先取出保存的 JSON。即使只要第一行的 20 个字，也会先反序列化其中的整份 `content`。

用 5,000 个短字符串拼出一个合法 JSON 数组，先用 Jackson 解析确认每次均有 5,000 项，再把整份数组的文本交给原生转存。与[业务响应本身有超长字段](research-interface-output-boundaries.md#网关已返回为什么-agent-仍读不到)分开验证。这里故意直接从转存入口开始，绕过更早的会话日志限制。

| 数组文本长度 | H2 中 value_json 长度 | 拿到转存路径 | 请求首行前 20 个字 | 直接回读整份 |
|---:|---:|---|---|---|
| 19,999,999 | 20,010,125 | 是 | 成功 | 完全相同 |
| 20,000,000 | 20,010,126 | 是 | 成功 | 完全相同 |
| 20,000,001 | 20,010,127 | 是 | 异常 | 异常 |
| 20,200,000 | 20,210,126 | 是 | 异常 | 异常 |

[JdbcStore](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-jdbc/2.1.0-beta2/) 使用 Jackson 解码存储对象。实测 Jackson 2.18.2 的 `getMaxStringLength()` 为 20,000,000。数组在原响应里分散成多个短值，存储后却成为一个字符串字段。最后两组读回均为 `StreamConstraintsException`。这解释了数据库行能写、路径也有，却连一小段都读不到的现象。[PostgreSQL 迁移的 TEXT 列](../../deploy/migrations/V17__workspace_store.sql#L22)不能代表应用端可回读的大小。本轮未测 PostgreSQL 字段容量。

**读得完还取决于剩余步骤。** [当前默认迭代数为 10](../../agent-service/web/src/main/resources/application.yml#L31)，经 [ChatService](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L919)传给运行时。[前轮模拟串行调用](research-analysis-context.md#一轮连续读取的实际代价)先用两次调用取契约和数据，再用八次续读，81,000 字符只读到 32,000 或 64,000。这里的 75 段是独立程序按返回位置读到末尾，绝不能推导出模型一轮会自动读完。只需核对特定原文时可以定点读取，统计整批数据应交给业务端。

## 将完整输出提前保存，是否真的有用

**第一组对照只改变工具返回值的组织方式。** 两组都跑项目运行时、JDBC 状态、JDBC 会话日志及同一个短答逻辑。实验组在合成工具回调里先用现有用户空间写原文，换一个存储对象核对能读首段，只向工具结果块返回长度、路径及引用说明。没有修改框架、项目或数据库表。第二问新建运行时并调用 [resume](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L609)，继续使用同一份 H2 数据和同一用户、会话。

| 原始字节 | 现有方式，当轮 / 回放 / 下一问 | 提前保存后，进入工具块的字节 | 提前保存后，当轮 / 回放 / 下一问 |
|---:|---|---:|---|
| 600,000 | 成功 / 可读 / 成功 | 96 | 成功 / 可读 / 成功 |
| 6,000,000 | 中断 / 可读部分记录 / 成功 | 97 | 成功 / 可读 / 成功 |
| 7,600,000 | 中断 / 解码失败 / 解码失败 | 97 | 成功 / 可读 / 成功 |
| 8,400,000 | 中断 / 缺工具结果 / 要求核实工具结果 | 97 | 成功 / 可读 / 成功 |

四组提前保存的文本均由另一个存储对象、本人的另一会话读回，逐字相同。另一用户拿相同引用均被拒。这个对照证明的是**缩小进入日志前的工具块**有用。96 或 97 是试验说明长度，没有包含完整业务摘要，不能直接照搬成产品响应。试验没有把原文暴露给真实模型，未证明模型会正确选择后续读取，也没有覆盖业务撤权、事务中断等问题。

**第二组验证超长文本的存储办法。** 换用包含表情的 20,000,001 个 UTF-16 单元样本，按不拆开代理对的边界分为 21 份，每份不超过 1,000,000 个单元。复用同样的原生存储，逐份核对总长和原文，全部一致，其他用户逐份均无权读取。模拟缺失第二份时，第二份报错，第三份仍可读。可见能读后一份不能证明前面齐备。正式采用时需要在全部成功后发布带顺序和覆盖范围的清单，任何一段缺失都不能报告读完。这里的一百万是试验参数，未决定产品限额。

**统一方案。** 完整业务数据优先留在业务节点。已有分页、文件、来源 URL 的工具直接返回带授权的引用、已核实汇总和覆盖范围。其余确需原样保留的长文本，在进入工具块之前复用共享工作区的用户隔离和读取能力。限制进入正文、元数据、事件和会话状态的总量，不能只缩短 `output` 却在 `metadata.content` 复制原文。原生转存继续处理适合它的中等文本。大批次优先采用业务端按记录分段或已有文件交付机制，避免所有工具都新增一套分块和存储协议。代价是要明确引用的归属、可用状态、权限复核、故障恢复和读取成本。

**较小改法。** 先在高频接口返回可核实汇总和少量明细。工具结果进入日志前按实际 UTF-8 体量及必要元数据做防护，超过已验证预算却没有有效引用时，给出范围、失败阶段及可执行的缩小查询方式。业务已写入或结果未知时保留回执与原调用标识，不能把“内容太大”当成允许重做的理由。这样可以先保护会话，但不支持无限扩大的原始明细交付。前面验证的提前保存方案属于候选设计，沿用此前暂缓修改 SDK 的决定。

## 复核方法与边界

- 仓库 `c10dac5`，JDK 21、AgentScope Java 2.1.0-beta2、H2 2.3.232、Jackson 2.18.2。通过标准输入运行内存实验，按[仓库已有运行时样例](../../agent-service/runtime/runtime-agentscope/src/test/java/com/djzy/assistant/runtime/agentscope/SharedAgentTest.java#L80)组装合成工具与固定的 `Model.stream`，正常走 `AgentscopeRuntimeAdapter.start/stream`。框架默认转存配置未改。用 `javap -p -c` 复核 `InvocationRecorder.append`、`ToolResultEvictionConfig.Builder`、`ToolResultEvictionMiddleware` 和 `JdbcStore`。
- 先用内存状态替身配真实项目日志与工作区扩大样本，再用 [PlatformAgentStateStore](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/PlatformAgentStateStore.java#L67)、[会话日志](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/ConversationJournalStore.java#L16)、两份工作区对象和新建运行时重跑上表八种组合。所有 JDBC 数据均来自独立内存 H2。换运行时仍在同一 JVM，不等同真实多节点部署。历史读取调用 `SessionJournal.messages` 与 `SessionTranscript.fromMessages`。
- 单独测试中间件、存储与 `read_file` 时没有绕回完整运行时。这让每一层的限制可以分清，也意味着超长文本的单层成功不保证整个调用成功。默认配置、日志和数据格式变化后需重新验证。
- 未启动项目服务、Docker 或真实数据库，未调用外部模型、接入业务授权和生产审计。实现前需在目标版本用隔离 PostgreSQL 重测两节点切换、异常中断、并发内存、同会话下一问和已有问题会话的可恢复性。不要为了排障清空用户历史。
