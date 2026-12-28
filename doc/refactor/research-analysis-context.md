# Agent 自主分析与大结果上下文

[返回第三轮总览](research-validation.md) · [工具结果大小与续读专项](research-tool-output-limits.md)

## 5 Agent 自主分析的边界

以“两段时间内，原本开过方案的医生有多少人后来没有再开”为例。应让模型理解前后期间、选对统计对象和比较条件，再让获授权的服务对全量数据计算。把前一批名单交给模型，反复续读下一批并自行配对，无法保证看完所有人。还要核对每一段数据已到齐，后期查不到记录的医生能否算作零。现有 [医生绩效接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L52) 只提供单月指标明细，有行数上限。任意两期开方分析仍需[业务事实与计算条件](research-analysis.md#第二轮调用核对)。

### 现有程序如何选择和执行

1. [网关工具目录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L97)按本轮候选提供接口详情和调用工具。模型可读 `interface_details` 后用 `call_interface` 传接口编码和参数，工具继续经过项目授权链。
2. [ChatService](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L919) 把迭代上限传给 [AgentscopeRuntimeAdapter](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L255)。[配置默认值](../../agent-service/web/src/main/resources/application.yml#L31) 为 10，可由 `AGENT_MAX_ITERS` 改写。迭代数、工具数和模型计费用量需分别测量。
3. [运行时装配](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L276) 使用原生压缩和共享日志，关闭本地聊天副本、通用文件工具、命令工具与子代理。共享结果路由有效时，由平台注册限当前用户的 `read_file`。普通启动配置的工作区存储[默认为 none](../../agent-service/web/src/main/resources/application.yml#L94)，[本机启动脚本](../../deploy/local-windows/start-local.ps1#L371) 显式指定 JDBC。无共享结果路由时，平台会同时关闭大结果转存和该读取入口。

### 已有真实模型证据

[T1-52 的真实模型验收](agent-interface-contract-audit.md#L104)已在隔离库查询合成医生绩效。模型一次 `interface_details` 用“挂号人次”检索 `metric_key`，一次 `call_interface` 选择 `2026-08`、`outpatient_visits`，取得的数值与样本一致。这是有单个动态字段的月度问题。此前[技能步骤试验](TASKS.md#L819)还观察到选对接口但未读技能详情、遗漏技能正文要求，另一次[明确提示后](TASKS.md#L823)完成了规定步骤。上述为不同阶段的历史样本。涉及完整性、授权或计算范围的必需条件应由服务校验。

[历史真实抽样](user-memory-research.md#L603)核对过技能选择、技能详情和医生样本的首次选择，其中业务目录为模拟网关。另一次[日常实例复验](user-memory-research.md#L682)记录真实模型在已知旧会话编号时完成两轮历史回查，共 5 次请求、19,494 Token。这些样本不能说明模型会自动完成跨期全量比较、正确处理不完整数据，或按成本最小的方式续读。先前的验收额度不自动沿用。

### 本轮隔离调用

- 基线为 `c10dac5`、JDK 21.0.2 和项目 [AgentScope Java 2.1.0-beta2](../../pom.xml#L34)。参照 [SharedAgentTest](../../agent-service/runtime/runtime-agentscope/src/test/java/com/djzy/assistant/runtime/agentscope/SharedAgentTest.java#L80) 通过标准输入调用已编译的 `AgentscopeRuntimeAdapter.start/stream`。日志、状态和工作区都在内存，禁用测试进程的工作区文件写入，本地索引未启用。没有启动服务、容器或连接项目数据库。未向供应商发送请求，计费 Token 为零。
- 使用固定返回的 `Model.stream`，工具和账号均为合成数据。先按 [SystemPromptComposer 的接口使用顺序](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/prompt/SystemPromptComposer.java#L83) 发出 `interface_details`、`call_interface`，给 `doctor.performance` 填入月份和指标。两次调用的后端都用内存替身，第一次只回 7 个字符 `details`，第二次返回下列样本。遇到转存提示时，让替身模型从中取得真实路径，之后每次根据真实 `next_char_offset` 串行调用注册好的 `read_file`，直到结束或用完迭代。此处故意选择逐页读完的高成本路线，用来测量它能否跑通。
- 对照试验中，未给合成的 `call_interface` 提供目标接口策略标签时，第二次调用得到 `Permission denied by rules`，只有第一次到过后端替身。按[目录现行规则](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L117)补上只读标签后两次都到达。说明[运行时会检查工具策略](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L82)，真实网关的执行授权和业务范围仍需另测。

### 一轮连续读取的实际代价

使用总长为 81,000 的单行 ASCII JSON，行内含长文本、末尾有 `truncated=true`。为观察连续累积，替身模型声明 256,000 的上下文窗口。每次模型请求最多发一个工具指令。表中“累计工具正文”逐次统计传给 `Model.stream` 的所有工具结果文本长度后相加，含重复带入的历史工具消息、预览、分页头和字符串转义，未计系统提示、工具定义、用户消息和回答。单位为 Java 字符串长度，不能当作 Token 或实际流量。

| 试验迭代上限 | 每段码点 | 实际续读次数 | 替身模型请求次数 | 读到的位置 | 累计工具正文 |
|---|---:|---:|---:|---|---:|
| 10 | 4,000 | 8 | 11 | 32,000，超限 | 184,631 |
| 10 | 8,000 | 8 | 11 | 64,000，超限 | 328,638 |
| 16 | 8,000 | 11 | 14 | 81,000，末段返回空续读位置 | 576,139 |
| 26 | 4,000 | 21 | 24 | 81,000，末段返回空续读位置 | 1,027,894 |

后二行只修改了测试请求的迭代值。前两行均观察到 10 个工具结果，随后有 `EXCEED_MAX_ITERS` 和 `TURN_END`。前两次工具调用已用来取详情和业务数据。模型请求数达到 11，说明不能直接把 10 次迭代当成 10 次模型计费上限。[聊天服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L1009)会记为失败，[实时投影](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L92)会给出“已达到最大推理步数”。

对照样本 `{"rows":[],"truncated":false}` 在同一调用顺序下只用 3 次模型请求，工具正文累计 43 个字符。这是测量短响应的基线，业务上不能用空列表代替全量统计。大样本即便分段读到最后，也只拿到了服务已返回的 81,000 个字符。业务接口未返回的行仍然缺失。模型可以并行调用、选取一段或提前结束，不能把表中请求数推算成所有真实用户的消耗。

### 设计与选择

**统一方案。** 沿用现有工具和角色授权。由业务接口在详情中列出可做的操作及适用条件，模型按语义选择“统计人数、按科室拆分、查看下降最多的医生、核对某位医生”之一。业务服务按当前用户可见范围执行固定 MyBatis 查询，对比时明确唯一标识、同期规则、分母、未开方及缺报处理。先返回全量汇总、覆盖期间、数据截至、口径、完整性和可继续查看的维度。模型依据结果和用户需要决定下一步。追问复用已核实的条件与数据版本，再次授权，条件或时点改变时明确说明。若只能查明细，应标明覆盖范围，无法计算的总体结论直接说明缺什么。详见[统计和权限](research-analysis.md)及[结果展示](research-results-files.md#第二轮调用核对)。

**小范围方案。** 先围绕一条可提供完整分母的真实指标，给出汇总和按需取明细两个只读入口。用现有字段描述和选项说明定义停查条件，先测只问人数、要求排名、追问一个人三种提问。短期减少重复取数，代价是其他分析类型还须逐一声明。优先试这条业务路径，用第二个结构不同的数据源验证后再抽取公共计算。当前演示数据不足以直接启用开方分析。

## 6 大结果、预览和压缩回查

### 何时转存，完整性标志还在不在

用 JDK 的 `javap -p -c` 核对本机 Maven 依赖 [agentscope-harness 2.1.0-beta2](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.1.0-beta2/) 的 `ToolResultEvictionConfig.Builder`、`ToolResultEvictionMiddleware`、`RemoteFilesystem.read`。默认阈值 80,000，预览参数 2,000，目录 `large_tool_results`。再通过上一节的实际运行时检查结果。测试长度均用 ASCII，不能据此折算汉字的 Token 数。

| 输入 | 第三次进入模型时看到的工具正文 |
|---|---|
| 80,000，启用共享存储 | 原正文 80,000，无转存路径 |
| 80,001 或 81,000，启用共享存储 | 两例均为 4,292，含路径、说明及首尾预览。这个长度随路径等变化 |
| 81,000，关闭共享存储 | 原正文 81,000，无路径 |
| 长 JSON 的 `truncated=true` 分别置于开头、中部和末尾 | 首尾两例可以看见，夹在约四万字符之后、末尾另有四万余字符的一例看不见 |

三类进度应各自说明。业务的 `truncated` 反映本次明细返回范围。工具的转存提示表示有更多已返回的文本可以继续读取。聊天的压缩摘要表示早期消息已从当前推理上下文收起。即使工具读到了文件末尾，仍须检查业务是否截断。即使业务数据完整，预览也可能看不到某个数。第二轮已确认[实时与历史工具卡](research-results-files.md#第二轮调用核对)也不提供明细截断标志。

### 分段读取对模型和存储的影响不同

平台 [SharedResultReader](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SharedResultReader.java#L34) 通过当前用户的远端文件系统读取。行号从零开始，`limit=0` 选至末尾。字符位置按所选行范围内的 Unicode 码点计，续读保持行范围不变。默认 4,000，单段最多 8,000。未传字符参数且正文较短时直接返回正文，不一定包含进度行。显式分页时返回 `next_char_offset`，最后为 `null`。

通过 [CanonicalWorkspaceStore](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/CanonicalWorkspaceStore.java#L41) 包裹计数用内存 `BaseStore`，沿用项目的用户隔离路由和真实 `RemoteFilesystem`。模拟原文为首行 `abc`、第二行 3,999 个 x 加一个表情和 76,992 个 z、末行 `last`，行间用换行符连接。共 81,001 码点，Java 长度 81,002。

- 同一用户换会话，选第二行，首段最后一个码点为 128512，正是完整表情。续读位置 4,000，接着取得 14 个 z。单独选末行拿到 `last`。另一用户使用相同路径、缺少身份、指定 8,001 单段上限，分别返回错误。
- 清零计数后，每段 4,000，从头读到末尾共 21 段。拼接与原文逐字相同。记录到 42 次底层 `get`，其中 21 次命中，命中的对象每次都带完整 81,002 长度的正文。
- 原因是远程层先按键取对象，再按行选取，平台随后切字符段。[平台工作区](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/PlatformWorkspaceStore.java#L28)包装原生存储时会同时核实相对键与绝对键。由此可见分段限制了返回模型的文字量，但服务端仍需处理完整对象。这里统计的是方法调用，未测 PostgreSQL 传输字节、缓存命中率、峰值内存、实际 SQL 次数或多节点吞吐。

### 压缩后能回查什么

继续用固定模型，窗口改为 32,768。第 1 轮查出 81,000 字符并续读第一段，后续 13 轮各输入约 6,000 字符、回复约 5,000 字符。摘要由固定文本替身返回，特意没有复述路径。工具目录中包含 `thread_history`，实际运行原生压缩、平台的摘要提示和日志读取。共 17 次主请求、2 次摘要请求。

- 第 7、12 轮发生压缩。第一次摘要请求的输入中有转存路径。第 7 轮主请求的工具正文从此前的 8,356 字符变为 0，之后没有新的工具请求。摘要中出现了 `thread_history(sessionId=…, seq=…)`。移除目录中的 `thread_history` 做对照时只出现框架原有提示，符合 [PerCallSystemPrompt](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PerCallSystemPrompt.java#L47) 和 [SummarySourceModel](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/SummarySourceModel.java#L22) 的条件。
- [SessionJournal](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionJournal.java#L114) 回读到 35 条消息，按最后一份摘要提示中的日志位置展开得到 27 个来源编号。[SessionTranscript.visibleMessages](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68) 保留 28 条问答，其中 21 条在该摘要的覆盖范围内，包括首问。可见问答不含工具路径。[PersonalHistory](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalHistory.java#L102) 还会复核跨会话资格、来源和筛选条件。本轮验证到日志和可见消息层，未发起真实账号的 HTTP 回查。
- 把第一轮保存的路径交给同一用户下的 `read_file`，从 80,970 读取 30 个字符仍能看到末尾的 `truncated=true`。说明路径已知时可以读取，摘要省略了路径且回答未提及时，依靠用户可见问答就不一定能找回它。不能为此把内部工具日志全部开放给历史搜索。

### 日志内还保留了什么

[平台工具适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L229)为工具事件附加 `metadata.content` 和结果大小。单独构造长 81,002 的 JSON，在中部放置唯一测试标记。转存后看到以下差异。

| 检查位置 | 本次结果 |
|---|---|
| 第三次模型调用入口的 `ToolResultBlock` | 常规输出块为 4,292 个字符，元数据里的 `content` 仍和原文逐字相同 |
| 原生内存日志经 `SessionJournal.messages` 回读 | 输出块内仍是转存路径及预览，元数据里的 `content` 仍为 81,002 个字符 |
| [OpenAI 扩展 2.1.0-beta2](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-extensions-model-openai/2.1.0-beta2/) 的 `DeepSeekFormatter.format`、`OpenAIChatFormatter.format` | 两者格式化的消息均含转存路径，均未包含原文中部的唯一标记 |

此次两种格式化输出都使用预览。原文仍能在内部日志对象中找到，后续评估数据保留、删除、[旧结果权限](research-revocation.md)和存储容量时，需要同时检查转存工作区和内部日志。未抓取真实供应商流量，也没有测 PostgreSQL 底层是否去重、压缩或保存多个物理副本。不要用完整 `Msg` 的序列化长度直接估算模型计费。

### 设计与选择

**统一方案。** 保留 AgentScope 原生转存、压缩与项目受限读取。对需要复查的业务分析，在可见问答之外，由平台维护与原始轮次、调用和创建者关联的分析结果说明。最少列出统计期间、数据截至、结果粒度、当前授权范围的可见说明、汇总是否完整、明细是否截断、剩余页和可重新查询条件。用户问“上次那批”时，先按当前账号、会话权限和业务资格取回该说明，再决定按原时点读取有权保留的副本，或明示按当前数据重查。平台不能单凭知道转存路径就判断原业务权限仍然有效。数据范围或资格变化时按[权限专题](research-revocation.md)核实旧副本如何处理。

不修改 SDK，不把原始工具日志塞进聊天历史。业务明细优先走受控分页或聚合接口。只有当真实负载证明按段取回整份文本造成瓶颈，并且来源无法提供业务分页时，再评估面向该类结果的分块存储和独立生命周期。需要同时评估内部日志副本，先核实哪些事件或审计读取了 `metadata.content`，避免影响现有调用观测。

**小范围方案，建议先做。** 选一个已能计算全量摘要的接口，优先将关键范围、完整性、单位和汇总放在有长度约束的短响应里，明细按需查询。仅调整 `truncated` 在 JSON 中的位置无法保证序列化、转存和摘要后仍可见。对缺失口径、未声明完整性、截断明细三类情况，回答分别注明限制。保留 `read_file` 用于有明确位置的少量核对。跨轮暂不承诺复原未保留数据版本的旧名单。

## 验收与用量控制

1. **先做零付费验证。** 按相同数据准备只问人数、追问前十、点查一人、要求列出全部、后期迟报、两次请求间撤权六类样本。程序核对已授权动作、参数、数字、分母、覆盖边界与停止原因。期望只问人数时不下载全部明细，缺报不得按零，超限不得以已完成结案，撤权后不能继续从旧工具结果取业务数据。对比短响应和逐页读取的执行次数、请求长度、存储读取、CPU 与并发内存占用。真正部署前仍需实测 PostgreSQL、多个 Agent 和真实数据范围。
2. **再按需要抽测真实推理。** 选择“没再开”和“仍开但下降”、同名指标、覆盖不全与追问旧结果这类容易误选的题。只发最小合成样本。按题记录主动选择、是否错误放宽筛选、是否需要追问、结论依据和实际费用。先人工复核，避免每次再调另一个模型评分。抽样结果只适用于相应模型、提示、工具目录和测试数据。
3. **单独计量分析成本。** 启用真实试跑前先约定总调用和 Token 预算。预留下一请求的完整输入、工具描述、最大输出与协议余量，摘要、重试及收尾也记账，再按供应商回执结算。余额不足时停在下一请求前，清楚告知核实到哪一步。现有[自动学习每日配置](../../agent-service/web/src/main/resources/application.yml#L37)服务于记忆整理，不能拿来证明分析试跑已有独立的消费限制。普通聊天、后台分析与质量评测是否分别设限需另行决定。
