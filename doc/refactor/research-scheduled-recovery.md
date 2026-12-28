# 定时任务跨节点中断后，如何判断是否交付

[返回第三轮总览](research-validation.md) · [上一轮执行与回放核对](research-delivery-evidence.md#07-有文字回复但缺少约定文件)

**调研范围。** 以 `c10dac5` 为基线。上一轮已验证仅有“HTML 报告已完成”也可能进入成功分支。本轮追踪另外三个时刻。文件已上传，数据库是否已登记？业务写入已发出，下一节点能否重做？模型已经正常结束，期次和聊天在什么条件下才对用户可见？

## 当前执行链的三个独立事实

| 事实 | 谁负责记录 | 不能据此断定什么 |
|---|---|---|
| 业务写入 | [网关](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L218)在转发后台写请求前登记开始，处理返回后登记结果是否确定。[网关 SQL](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L21)记录已尝试、写入中、结果不确定 | 写入已尝试不代表业务成功。已清除写入中标记也可能是明确拒绝，不能据此把每次写入算作成功 |
| 报告文件 | [工具装配](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L886)在 Agent 内接入 [save_scheduled_report](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L47)，先生成对象键并上传，再[有条件登记](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L280)期次上的附件编号和文件名 | 保存附件直接调用对象存储和任务服务，不经过网关的业务写入标记。只有存储对象不能证明登记成功，登记成功也不能证明期次已发布 |
| 结束和发布 | 正常终止事件在无错误、无待确认、无工具失败时[尝试记录已观察完成](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L1018)。[正常结束](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811)或[失联核实](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L302)请求结案。最终状态由[期次更新](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)决定 | 观察到结束不是发布。即便已经发布，[下载](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L86)还须核验本人成功期次并读到对象。文件可下载也不证明内容符合业务口径 |

**跨节点边界。** [计划扫描](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskJob.java#L20)先查过期执行记录，再登记、领取到期任务。[过期查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L226)每次最多取 16 条，并未为这些记录独占恢复权。[恢复入口](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L279)先申请会话执行权，繁忙时返回，后续扫描再查。账号不可用时直接请求取消，未核实的写入仍由最终 SQL 保护。

[领取](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L142)增加尝试序号。附件登记与写入开始还要通过有效期和权限检查。[结案](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)检查期次、账号、领取批次及正在执行的状态，允许过期批次在尚未被替换时收尾。进入排队或终态后旧批次不再满足状态条件，下一次重新领取后序号也不同。判断依据是[实际更新条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L11)，不能仅凭“凭据已过期”推断旧进程已经退出。

## 离线调用与证据范围

JDK 21.0.2 的 JShell 从标准输入执行。本地 Surefire 依赖、AgentScope 2.1.0-beta2 与已有编译类，未重新构建。核对当前源文件和加载路径。MyBatis 直接读取仓库中的 [ScheduledTaskMapper.xml](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L1)，用 `XMLMapperBuilder` 和 `getBoundSql` 展开八条语句，未连接数据库。Mockito 模拟返回行数、数据库回执和会话状态，内存 Map 按对象键保存字节，事务回调在本地直接执行。未访问真实账号、对象存储、业务接口或模型，未运行两台服务器。

### 试验一　附件登记的回执丢失

实际调用 [ScheduledReports.invoker](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L47) 和 [ScheduledTasks 的登记方法](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L306)。同一账号、会话、期次，第一次提交 `report.html` 和文字标记 `report-v1`，需要对照时模拟下一次领取并提交 `report-v2`。允许调用，控制登记结果。标记用于区分对象，不验证 HTML 正文。

| 模拟登记结果 | 首次工具返回 | 首次留下的对象 | 同期下一批次再保存 |
|---|---|---|---|
| 返回一行，已登记 | `OK` | 1 个 | 拒绝重复保存，仍关联 v1 |
| 明确返回零行，复查无登记 | `DENIED` | 已调用一次删除，剩 0 个 | 未模拟 |
| 抛出异常，替身没有登记 | `ERROR` | 留下 1 个未关联对象 | 新建并关联 v2，剩 2 个对象 |
| 抛出相同异常，替身已经登记 | `ERROR` | 1 个，已关联 v1 | 拒绝重复保存，仍关联 v1 |

异常时保留对象符合[现有保护逻辑](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L77)。两种异常对调用方表现相同。仅凭错误删除对象可能损毁已登记附件。仅凭重新上传则可能多留一个对象。表中的第二次提交是人为输入，实际能否再次领取受恢复分支限制。

### 试验二　附件已在，结案却因下次是否调用工具而不同

实际调用 [ChatService.runRequest](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L883)，通过装配出来的调用器执行报告工具，再调用 [completeScheduled](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811) 与 [ScheduledTasks.settle](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L311)。设为一次性计划，模型正常结束、无拒绝和超时，持久历史有本期非空末条答复。Mapper 替身将请求状态原样返回，并提供下一次时间为空的计划。

| 给定条件 | 工具结果与失败记录 | 真实方法向 Mapper 请求 | 附件对象 |
|---|---|---|---|
| 新保存成功 | `OK`，无失败记录 | 成功，随后请求删除一次性计划定义 | 本次文件 |
| 登记已生效但回执丢失 | `ERROR`，有失败记录 | 失败，随后请求删除计划定义 | 本次文件仍在 |
| 同期下一批次已有附件，模型再保存 | `DENIED / SCHEDULED_REPORT_EXISTS`，有失败记录 | 失败，随后请求删除计划定义 | 仍为原文件 |
| 同样已有附件，模型只回文字 | 未调用，无失败记录 | 成功，随后请求删除计划定义 | 仍为原文件 |

**原因。** [模型工具调用结果](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L901)按工具名和接口或技能编号记录失败，拒绝重复保存也会记一次失败。结案检查这份记录，未主动查询本期是否已有可复用文件。[期次上的附件编号](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L280)没有随领取批次划分。MyBatis 展开的 `expired`、`take` 和 `takeConfirmation` 返回列不包含附件编号，`retryExpired` 不清空附件，`hasCurrentReport` 按当前领取资格检查同一期是否有附件。因而只有“已存在”这一事实，不能说明它与本次正文、数据截至时间相符。

**下载核对。** 实际调用 [download](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L86)，替身不返回可下载文件名时得到 404，读取对象 0 次。替身返回文件名后，对象确实缺失为 404，存储不可用为 503，对象存在则可读。公开下载路径的 404 不能作为内部重新生成的依据。还须区分未发布、无权读取、缺对象等原因。

**限制。** 试验二人为构造第二次领取，未证明某次真实中断必然形成该输入。特别是附件已登记而历史已包含同一轮时，下一节核实的恢复逻辑通常不会把它重新排队。

### 试验三　接手机器应该补跑、恢复确认还是停下

实际调用 [ChatService.recoverScheduledTurn](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L279)，经过会话执行权申请、恢复判断和 [ScheduledTasks.settle](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L311)。用替身控制会话繁忙、确认快照、期次更新与回执。示例为一次性计划，计划仍在、下次时间为空。无特殊说明时结案返回请求的状态。下列 11 个输入分支独立验证。

| 接手时的模拟事实 | 实际调用行为 | 请求删除一次性计划定义 |
|---|---|---|
| 会话仍繁忙 | 返回，未调用期次 Mapper | 否 |
| 无历史、无确认、未尝试写入，允许重排 | 只请求 `retryExpired` | 否 |
| 同上，重排返回零行，失败结案仍有效 | 再请求 `failed` | 是 |
| 只有工具事件，没有末条答复 | 直接请求 `failed`，未重排 | 是 |
| 有末条答复，未记录已观察完成 | 直接请求 `failed`，未重排 | 是 |
| 已尝试业务写入，当前无写入中或不确定标记，没有完成证据 | 直接请求 `failed`，未重排 | 是 |
| 写入仍在进行，也有完成标记和文字 | 请求 `outcome_unknown`，未读取确认快照 | 否 |
| 已领取确认但没尝试写入，快照匹配，释放成功 | 调用释放确认，再请求 `awaiting_confirmation` | 否 |
| 快照同样匹配，已领取确认且已尝试写入 | 未释放确认，直接请求 `outcome_unknown` | 否 |
| 旧批次重排返回零行，结案也未命中 | 尝试请求 `failed`，未拿到更新结果 | 否 |
| 已尝试写入，当前无写入中或不确定标记，已观察完成且有答复 | 请求 `succeeded` | 是 |

非繁忙组均观察到一次释放会话执行权。这里观察的是请求与调用次序，数据库是否成功提交由替身控制。删除计划定义不会删除执行历史，[历史查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L84)直接读执行记录。

**恢复时的两条限制。**

- [重排 SQL](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L237)还要求当前批次、已过期、仍有资格、未尝试写入、恢复次数小于 2、已用时间加本次租期用时仍低于预算。Mapper 返回零行可能表示预算不足，也可能是别的节点已经处理。不能把 Java 里调用过 `settle(failed)` 当作数据库最终写入失败状态的证据。
- [恢复确认](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L311)优先核实匹配的快照。已领取确认、未尝试写入时才会尝试[释放原领取](../../agent-service/state/src/main/java/com/djzy/assistant/agentstate/PlatformTurnStore.java#L60)。已有写入时不能因附件缺失而再次提交确认。

### 试验四　业务端返回后，网关记录是否仍能更新

直接调用已编译的 [GatewayDataController.endpointCall](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L87) 和 [ScheduledGatewayIdentity.Execution](../../gateway/src/main/java/com/djzy/assistant/gateway/scheduled/ScheduledGatewayIdentity.java#L85)。用内存替身提供允许访问的常规测试接口、同一会话身份和结果，写接口设为免二次确认，显式测试其仍按写入跟踪。没有走 HTTP 连接、令牌解析、签名校验或真实 SQL。所有下游状态与更新行数均是实验输入。

| 测试输入 | 实际调用 | 返回 HTTP 及执行判断 |
|---|---|---|
| 写入登记返回零行 | 仅尝试开始登记，未调下游 | 409 `NOT_SENT` |
| 下游客户端明确报告未发送 | 开始，调用客户端，结束时不确定标志为假 | 502 `NOT_SENT` |
| 下游返回 400 | 开始，调用客户端，结束时不确定标志为假 | 400 `REJECTED` |
| 下游返回 408 或 500，分别调用一次 | 开始，调用客户端，结束时不确定标志为真 | 408 或 500 `UNKNOWN` |
| 客户端报告发出后超时 | 开始，调用客户端，结束时不确定标志为真 | 504 `UNKNOWN` |
| 下游返回 200，结束登记更新一行 | 开始，调用客户端，结束时不确定标志为假 | 200 `COMPLETED` |
| 下游返回 200，结束登记更新零行 | 同样尝试结束登记 | 200 `COMPLETED` |
| 对照组为读接口，返回 200 | 仅调用客户端 | 200 `COMPLETED` |

**两种容易混淆的结果。**

1. [网关开始登记](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L21)将 `write_attempted` 设为真。即使客户端随后明确报告未发出，[结束登记](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L30)也不清除已尝试标记。当前只知道这一期曾走到写入步骤，无法仅凭期次区分“本次明确没发出”和“前一次已经成功写入”。不能因最后一次未发送就放开整轮重跑。
2. 网关的 `COMPLETED` 描述本次下游响应。[结束登记方法](../../gateway/src/main/java/com/djzy/assistant/gateway/scheduled/ScheduledGatewayIdentity.java#L88)没有消费影响行数。结束时零行仍然向调用方报告下游成功，数据库可能已先被恢复节点结为待核实。网关返回不能替代期次的最终状态。上述实验只输入了零行，没有认定线上发生过该时序。

## 跨节点时序推演

以下是由上述调用与 Mapper 条件共同推导的可达分支。没有启动多台服务或实测数据库并发。

| 节点 A 中断或迟到的位置 | 节点 B 能看到的事实 | 当前可能出现的结果和建议 |
|---|---|---|
| 对象已写入，附件尚未登记 | 期次暂无附件编号，随机对象键只在 A 的本次调用里生成 | B 无法按期次定位这次对象。若允许重排，另一次上传可能产生无关联对象。应在上传前登记候选编号，或使用能从期次和交付版本确定的键 |
| 附件已登记，未记录正常结束 | B 仅按完成标志、历史、快照、写入状态决定如何恢复 | 有同轮历史时可能失败。没有历史且符合重排条件时，保留的附件可能遇到试验二的分歧。先核对原附件与所需交付内容，再决定是否补交 |
| 网关已登记开始，业务实际完成但回执晚到 | B 查到仍在写入，先把状态改成待核实 | [迟到回执](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L30)要求仍在运行，可能更新零行。应保留业务操作号，向原业务服务核实。不能用重新提交代替查询 |
| 已观察正常结束，结案前退出 | B 能核对同轮答复，同时没有未确定写入 | 可能直接按成功结案。应对旧文件、缺件或需核实的存储状态执行与正常结案相同的检查 |
| 成功更新已提交，A 没拿到回执 | 终态不再符合[过期查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L227) | 不会仅因这次回执丢失被重新领取。按执行编号读回原状态和报告，不再创建新期次。是否已被用户点开是另一件事 |

**还有一个权限取舍。** [撤销定时能力](../../deploy/migrations/V54__scheduled_owner_user_id.sql#L73)会取消排队与待确认项目，使运行中凭据失效。当前[结案条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)仍允许已有成功请求在无待核实写入时登记成功。[下载条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L286)检查当前账号归属与成功状态，未要求仍有计划管理能力。关闭未来调度、禁止新的发布和收回历史报告的访问权需要分别定义。

## 处理建议

**统一方案，按期次记录交付要求和执行结果。** 推荐用于希望可靠支持“既有业务操作又有报告、跨节点中断后还能核对”的目标。沿用一次性任务结束后删除定义、周期计划保留、每期一个报告、原聊天交付与现有权限规则。无需迁移到新的任务框架。

1. **计划和期次。** 创建或修改时记录用户明确要求的格式、是否必须交付文件、是否允许无数据说明。[期次登记](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L132)同时固定要求与计划修订。保留原话术供模型选技能。执行阶段记录本期实际使用的数据期间、来源或版本，便于区分同一计划的新旧数据。没有可靠数据版本时明确说明无法自动断言两份报告相同。
2. **附件登记和核实。** 在执行记录或独立附件记录上登记本期候选编号、预期字节数及内容摘要，校验当前批次并提交短事务，再在事务外执行不可覆盖上传。恢复节点按候选编号检查原对象和登记，必要时读回内容校验摘要。不要在持有行锁时访问对象存储。上传后由当前有效批次有条件地确认附件。有权恢复的节点可核实旧批次对象，但旧进程不得覆盖新决定。相同交付要求、相同证据版本且内容核实一致时复用。内容不同或无法证明一致时保留差异并报告，不静默覆盖。
3. **业务写入。** 由网关保留每次写请求的操作编号、目标、先后顺序和回执，关联期次与领取批次。复用现有请求号作关联，不能据此假设业务端天然幂等。[现有计划管理回执](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L53)只覆盖管理计划等动作。需要自动核实业务副作用时，由相关业务服务提供按操作号查询的事实。没有该接口就保留人工核实，继续禁止盲目重放。迟到回执作为对应操作的证据追加，不能由旧批次直接把整期改成成功。
4. **正常结案与失联核实。** 在 Agent 服务中复用同一判断。先处理写入状态和确认快照，再核对正文、约定附件、有效权限。业务结果未明仍为待核实。存储暂时不可用只安排核对文件，不能直接等同文件缺失。临时等待设置核实截止时间和尝试上限，超限明确告知缺少什么，未获授权不自动补发。只有业务结果确定且可安全独立重做时才考虑补交文件。成功登记后用户通过已授权的原聊天和历史查看。
5. **调度和界面。** 分开显示业务结果与交付结果，例如“导出已完成，报告暂不可读取”。若增加非终态，同步调整[数据库状态约束](../../deploy/migrations/V40__agent_scheduled_tasks.sql#L28)、过期扫描、[后续期次领取](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L153)、[一次性计划清理](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L311)、[聊天展示](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L33)和[修订号](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L274)。现有修订号只聚合期次编号、状态和尝试序号。若仅更新附件或交付子状态还要让原聊天刷新，需将该变化计入通知或修订。

**小范围方案，先避免错误报成功。** 在计划和期次上增加可选的必交附件格式，正常结束和过期恢复复用一次内部只读检查。调用现有对象存储核对已登记文件是否存在、格式与大小基本可用，失败明确显示“缺件”或“存储暂不可用”。保留业务写入跟踪和确认机制，不自动补交、不重复执行。重复保存时若已有文件，只有能核实符合本次交付要求才可复用。这个范围可以提前拦截只有正文的假成功，但无法找回上传后未登记的随机对象，也无法证明同一期中多次写入的具体结果。若目标包括无人值守恢复，仍需要统一方案。

### 需要业务确认的边界

- 用户要求报告时，缺件能否先交付文字说明？建议明确标注部分完成，不能显示完整成功。是否自动补交一次，需区分可重复的只读报告与已经发生的业务写入。
- 同一期因恢复跨日且数据已刷新，是否仍要按原截止时刻出报？建议保留原依据，无法重现时明确注明数据时间变化，避免把新旧数据混为同份报告。
- 仅附件暂不可核实时，下一期是否照常执行？建议没有未核实业务写入时允许后续独立期次继续，有未知写入时保留现有阻塞规则。附件核实等待多久、超限如何通知仍待确定。
- 撤销计划功能后，是否允许已完成报告继续下载、运行中报告继续发布？建议历史访问与新投递分开决定，敏感业务数据继续遵守业务范围要求。

### 后续需要真实环境验证

使用独立测试账号和业务回执样本，对 A 上传前后、登记前后、网关回执前后、正常结束标记前后、结案提交前后分别制造中断。B 接手期间再让 A 的调用迟到。逐项核对业务实际写入次数、期次最终状态、对象数与内容摘要、可下载文件、原聊天消息数、后续期次和旧账号撤权后的可见性。补测两个恢复节点同时读取同一期、存储短暂不可用后恢复、重复确认和一次性计划自动清理。本次离线实验不能替代这些验收。
