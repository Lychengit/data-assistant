# 技能脚本少了一段结果，模型为什么仍会看到成功

[本轮总览](research-tool-output-limits.md) · [沙箱运行与迁移手册](../沙箱运行与迁移手册.md#41-大结果如何转存和跨节点读取) · [转存和续读的前轮实测](research-analysis-context.md#6-大结果预览和压缩回查)

**最先丢数据的是 AgentScope 的 Docker 输出读取。** 每次执行，标准输出和标准错误各捕获前 524,288 字节（512 KiB）。当前 SDK 随后按解码后的 Java 字符串长度判断有没有截断。纯英文刚好填满，可能完整却报错。中文超过上限，可能丢掉结尾却仍显示成功。成功转存只能保留已经捕获的文字。

本轮用真实 SDK 方法和仓库执行器核实到工具结果块及转存写入参数。进程、存储用内存替身。下文没有认定实际用户的某次任务已丢数据。改法供选择，延续此前暂缓修改 SDK 的决定。

## 同一个返回值既可能完整也可能缺了结尾

假设脚本把“总计”放在最后一行，整行刚好在 SDK 读取范围之外。用下面的两份标准输出模拟，脚本都正常退出，标准错误都为空。字符“中”按 UTF-8 占 3 字节，`ab` 占 2 字节。

| 对照 | 脚本实际输出 | 原始字节数 | SDK 交给 Java 的内容 | 工具状态 | 转存写入 |
|---|---|---:|---|---|---|
| A | 174,762 个“中”加 `ab` | 524,288 | 174,762 个“中”加 `ab` | SUCCESS | 174,764 个字符 |
| B | A 后面再加 `CUT` | 524,291 | 174,762 个“中”加 `ab` | SUCCESS | 174,764 个字符 |

两次 SDK 的 `truncated` 都为假，结果块的输出相等，转存写入的字符串也逐字相等。B 最后三个字节没有传给转存层。两次都没有乱码或替换字符，单靠检查乱码无法发现。即使模型把 `read_file` 一直读到结尾，也无法恢复 `CUT`。这里直接核对写入参数，没有借助预览长度推测丢失。

## 从脚本到模型，哪一步决定结果

1. [本轮工具调用器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L887)绑定当前用户凭据。[工具分发](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L269)将 `run_skill_script` 交给专用分支。先检查本轮查看过的脚本入口，随后[核实附件与版本](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L92)。脚本正文由 Agent 节点的执行器取回，输出不经过 `call_interface` 的网关业务响应处理。
2. [执行器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L161)调用 `sandbox.exec`。当前 [AgentScope 2.1.0-beta2](../../pom.xml#L34) 的 [harness 发布包](https://repo.maven.apache.org/maven2/io/agentscope/agentscope-harness/2.1.0-beta2/) 中，`DockerSandbox.doExec` 分别读取两个流。`readStream` 读满后跳过剩余字节，不记录是否确实还有字节。随后按 UTF-8 解码，任一路的 `String.length()` 达到 524,288 即标为截断。该长度的单位为 UTF-16 代码单元。读取抛出 `IOException` 时，该流直接返回空字符串。
3. [项目处理执行结果](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L168)时，启用快照会先尝试保存工作区，再检查执行状态和截断标记。标记为真就抛出 `ScriptRejected`，否则返回 `ExecResult.combinedOutput()`。因此输出不完整时，脚本仍可能已执行且保存了工作区文件。重试前应先核实已有文件与操作，不宜自动重跑。
4. [脚本工具分支](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L446)将正常文本交给 `ok`，把截断异常交给 [denied](../../common/agent-spi/src/main/java/com/djzy/assistant/spi/tool/ToolInvocationResult.java#L41)。实测被拦下时，内部错误码为 `TOOL_DENIED`，原因是 `SCRIPT_OUTPUT_TRUNCATED`。[工具适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L198)给模型准备的状态是 `DENIED`，正文为“脚本输出被沙箱截断，请缩小结果范围”。这条提示本身不能说明用户权限有问题。
5. [共享结果转存启用时](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeRuntimeAdapter.java#L285)，原生 `ToolResultEvictionMiddleware.maybeEvict` 对本工具文字按 Java 长度判断，超过 80,000 才尝试写。实测 80,000 个“中”（240,000 字节）未写，80,001 个“中”完整写入。第 4 步被拦下的例子仅有短错误提示，没有转存原脚本正文。漏报截断的例子则正常转存了残缺正文。这里没有使用早期文档里的 20,000 字符限制。

## 两路分别卡在哪里

在成功退出、未用快照的条件下，以进程替身提供如下输入，跑过 SDK 读流、项目判断和原生转存判断。表中 ASCII 使用单字节字母，文本末尾没有额外换行。

| 输入 | SDK 观察 | 平台和转存结果 |
|---|---|---|
| stdout 为 524,287 字节 ASCII | 完整，未标截断 | 成功，写入全部 |
| stdout 为 524,288 字节 ASCII | 完整，误报截断 | 拒绝，无原文转存 |
| stdout 为 524,289 字节 ASCII | 少 1 字节，标为截断 | 拒绝，无原文转存 |
| stdout 为 `OK`，stderr 为 524,288 或 524,289 字节 ASCII | stderr 分别误报、正确报截断 | 两例都拒绝，stdout 的 `OK` 也没交付 |
| stdout、stderr 各为 524,287 字节 ASCII | 两路都完整 | 含分隔标记共 1,048,584 字符，完整写入 |
| stdout 为 174,763 个“中”，共 524,289 字节 | 最后一个汉字被截开，产生 U+FFFD，未标截断 | 成功，写入含替换字符的内容 |
| stdout 为 131,073 个 🌸，共 524,292 字节 | 丢最后一个表情，无乱码，未标截断 | 成功，写入前 131,072 个表情 |
| stdout 为 `OK`，stderr 为上文 B | 仅 stderr 丢尾，未标截断 | 成功，合并后写入 174,776 个字符 |
| 两路各为上文 B 的长度，末尾均有 `CUT` | 两路各丢 3 字节，都未标截断 | 成功，合并写入 349,538 个字符 |

**另有与大小无关的异常。** 让标准输出读取直接抛出 `IOException`，标准错误为 `diagnostic`。SDK 仍给出退出码 0、空 stdout、未标截断。项目生成 `SUCCESS` 和正文 `[stderr] diagnostic`。若两个流都抛异常，工具块为 `SUCCESS`，正文却是“工具暂不可用，请稍后重试”。正常退出且没有任何输出、或只写了 80,001 个空格，也会得到后一种结果。原因是适配器对空白正文替换了提示，状态仍按执行结果生成。若需要区分“无需返回文字”和“读取失败”，必须保留读流的失败信息。

## 两种改法能识别多少问题

单独验证了 88 组边界。选 ASCII 字母、é、中、🌸 四种字符，每种分别放在 stdout 和 stderr，一次只有一路非空。总长度从 524,283 到 524,293 字节，每次加 1。除不尽的字节在开头用 ASCII 补齐。用原字节与实际捕获文本核对是否丢失。三列结果依次来自原 SDK、对 SDK 返回值的保守检查和独立的内存读流算法。后两种均未接入项目。

| 原始输入 | 现有 SDK | 项目按每路 UTF-8 字节复核 | 在流上多读一个字节 |
|---|---|---|---|
| 未满 40 组 | 40 组完整通过 | 40 组通过 | 40 组通过 |
| 刚好填满 8 组 | 误拒 2 组 | 8 组都需待核 | 8 组完整通过 |
| 超过上限 40 组 | 识别 10 组，漏掉 30 组 | 40 组都拦下 | 40 组都识别 |

这些是刻意构造的 UTF-8 边界，不代表实际用户出错率。原始流方案另注入读取异常、剩余数据排空异常、非法 UTF-8，均能单独识别。没有测试真实 Docker 管道、阻塞与超时。

**统一方案，优先核对新版原生实现。** 在实际读 stdout 和 stderr 的地方分别保留原始字节和读取状态。捕获到上限时再读 1 字节，只有读到额外数据才判超限。两路继续并行排空，保留执行时限和取消能力，不能因一端停止读取而阻塞子进程。只对完整数据严格解码。读取或解码失败单独报错。若后续 AgentScope 正式版满足上述行为，直接沿用。否则先考虑向上游反馈，避免仅为这一步自行复制整个 Docker 执行器。需要区分“结果过长”“输出读取失败”“执行失败”和“权限拒绝”，可在平台现有结果与适配器中传递安全提示，不把工作区内容或原始错误直接暴露给模型。对成功且允许无输出的技能，明确回复“执行完成，无文本输出”。

**小范围方案。** 在 `SkillScriptRunner` 合并前保留现有截断判断，并对 stdout、stderr 各自按 UTF-8 重新计算字节数。任一路达到 524,288 即标为“达到捕获上限，无法确认完整”，禁止依赖这批文本发布完整统计。对合法 UTF-8 输入，边界正好落在字符间时重新编码仍为上限，截开多字节字符时替换字符可能使重编码长度超过上限。不能对合并后文本做同样检查，前面两路均为 524,287 的例子会被错误拦截。该方案要随 SDK 阈值变化同步核对，无法识别已被 SDK 吞掉的读流异常，也无法区分 A 和 B。

**建议与复验。** 按原决定暂不修改 SDK。优先让需要交付大量明细的脚本输出简短统计，并通过已授权的文件交付方式提供明细，单独校验生成文件。工作区快照本身不等于用户已经收到文件。需要在现版依赖结果做自动业务判断时，先讨论上面的保守检查，接受满额样本需待核的代价。采用统一方案前复跑 88 组及读流异常，再用真实容器覆盖同时写两路、超时、快照保存成败、未授权文件访问和用户跨节点续读。完整结果应能逐字核对，无法确认时不可作为完整报告交付。

## 证据范围

仓库 `c10dac5`，JDK 21、Mockito 5.14.2。核对本机 `agentscope-harness-2.1.0-beta2.jar`，SHA-256 为 `d351689ecab6ab81b2a00106e455acccae751236c822a91276e11ec5e1925b52`。可用 `javap -p -c` 查看 `io.agentscope.harness.agent.sandbox.impl.docker.DockerSandbox` 的 `doExec`、`readStream` 和两路读取任务。项目四个源文件 `SkillScriptRunner`、`GatewayToolPlane`、`PlatformToolAdapter`、`ToolInvocationResult` 在内存重编后的 13 份字节码均与加载产物一致。

用内存替身代替进程启动，调用原生 `DockerSandbox.doExec`。把该次得到的 `ExecResult` 送入项目原有 `SkillScriptRunner.execute` 的沙箱替身，再经模拟已读入口的 `GatewayToolPlane.runScript`、`PlatformToolAdapter.toBlock` 和原生 `maybeEvict`。记录写入内存文件系统的参数。各段分别验证，未执行真实脚本、授权、对象下载、容器创建、工作区快照、PostgreSQL 写入或模型请求。
