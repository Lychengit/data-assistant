# 从两个月的绩效监测到打开原报告

[第九轮总览](research-decisions.md) · [交付和监测](research-monitoring-decisions.md) · [报告批次](research-report-delta.md) · [接口与文件](research-results-files.md)

**优先讨论两件事。** 用户说“对比七八月”时，八月查成功会清掉七月在同一接口上的失败记录。“我的定时任务”先打开 A 再打开 B，A 的迟到响应能把 B 的记录换成 A 的。前者涉及报告内容能否核实，后者影响用户点开的究竟是哪份报告。两处都能用本地现有方法构造，尚无真实用户发生频率数据。

下文用同一问题串起六个议题。假设用户要监测某科室两个月的门诊总量，下降超过 20% 才提醒，还要能纠正报告、从院内系统重新打开。当前定时计划按话术交给 Agent，尚无这套完整的监测、看板和院内系统接入功能。数值、账号、入口和时间均为合成样本。

## 监测条件需要什么数据（06）

[医生绩效](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L60)按月返回医生明细，按[数值降序和医生编号](../../interface-doctor/src/main/resources/com/djzy/assistant/iface/doctor/repo/JdbcDoctorQueryExecutorMapper.xml#L13)排序后多取一行判断截断。用户要比较科室总量，就要先确认指标允许逐医生累加，且两期范围可比。以下仅对允许求和的指标计算。

### 两次都收到 100，能否静默

假设基期总量已确认为 200，比较期只允许看到按上述顺序排第一行的结果。在内存算两种完整输入。

| 比较期原值 | 交给调用者的第一行 | 截断 | 实际合计 | 正确判断 |
|---|---|---|---:|---|
| D1 为 100、D2 为 100 | D1 为 100 | 是 | 200 | 不提醒 |
| D1 为 100、D2 为 50 | D1 为 100 | 是 | 150 | 下降 25%，提醒 |

可见行完全相同。把第一行当成全科合计，两组都会误算为下降 50%。只看 D1 是否下降，两组都会静默。即使补齐首行的全部列，也得不到 D2。

**另做了一次调用对照。** 七月固定两行，八月分别注入完整两行、截断一行、无匹配零行，直接调用 [GatewayToolPlane.mapSuccess](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L506)，再把结果交给下节的实际定时调用器。三种八月响应均为 `OK`，元数据分别是 `2/false`、`1/true`、`0/false`（行数/截断）。在都已有一段结束答复的设定下，三次均请求按成功结案。[现有逻辑会提醒模型截断](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L540)。该试验没有运行模型，不能断言模型一定会误答。它说明仅依据工具成功无法决定能否静默。

- **统一做法。** 让医生服务按当前身份核实范围，用固定 MyBatis 查询同时给出两期总量、统计对象、范围是否可比、是否报齐和取数批次。明细单独分页。总量本身可核实时，明细只给前十仍可判断总量。Agent 只让满足条件的期次进入说明和交付。跨期数据不完整时复用[待数据处理](research-monitoring-decisions.md#等数时推迟老期次会挡住下一期)。
- **小范围做法。** 只支持一个确实能拿全的已授权范围。两个月的结果都不截断，指标可累加，业务端确认范围、记录完整和零值语义后才算。缺任一条件就显示无法核实。明细量一大，此法会频繁无法判断。明细未截断也不证明上游报齐。
- **建议与验收。** 科室监测优先用统一做法。保持第一行不变，仅换第二行，完整汇总应从静默变成提醒。撤掉汇总只留截断行，两组都应进入无法核实。另测业务明确返回 0 与没有匹配行，两者不能合并。

## 后一个月成功会消除前一个月的失败吗（07）

**会。定时任务按工具名和接口编码清除本轮内的失败标记，没有区分月份。** [调用请求](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L122)把月份放进 `args`。[定时执行包装](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L901)维护这份失败列表。两个月的调用都落在 `call_interface/doctor.performance`，后一次成功就移除这个条目。[结束方法](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811)先看这份列表，再看是否正常结束且有答复。

反射调用真实 `ChatService.runRequest`，通过其 `toolInvoker` 逐次执行，再调用 `completeScheduled`。七月失败用拒绝结果，成功用合成响应。每组均设定无停止、无确认、无其他错误、已正常结束，历史里有一段非空回答。下表最后一列是传给 `ScheduledTasks.settle` 的请求，未执行数据库更新。

| 顺序 | 每步后的失败条目数 | 请求结案 |
|---|---|---|
| 七月失败 | 1 | 失败 |
| 七月失败，八月成功 | 1 → 0 | 成功 |
| 八月成功，七月失败 | 0 → 1 | 失败 |
| 七月失败，原条件重查七月成功 | 1 → 0 | 成功 |
| 七月失败，另一接口成功 | 1 → 1 | 失败 |

第二、三组获取的业务资料一样，结案请求却相反。第四组说明禁止清除任何失败也不合适，真正补查成功的资料应该可以继续用。这里没有检查业务写入。[最终状态还受写入待核实等条件影响](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)。

- **统一做法。** 固定报告在业务侧返回实际覆盖的期间、指标和范围。交付时按用户确认的要求逐项核对，缺七月就只标明七月未取得。允许后续有效来源补齐，允许无关的探索失败。普通自由对话仍由模型说明查到了什么，不从工具调用顺序猜测全部任务目标。需给有明确交付要求的报告定义合格条件，并同步[结束与中断恢复](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L302)。
- **小范围做法。** 先对同一接口本期既成功又失败的情况保留提示，不再只显示最后一次调用的状态。对比报告缺乏覆盖依据时，标明需要核实，暂不驱动自动监测。单凭此提示无法判断重试是否已经补齐。
- **建议与验收。** 两期监测与上节共用一个返回两期依据的业务结果。勿通过比较网关完整参数来推测替代关系。将第二、三组互换顺序后，都不应发布完整两期结论。补查七月且八月也齐备后可交付，失败的是可选说明时不应丢掉已核实报告。

### 扩大到十组条件，按月份记成功就够了吗

**补充规则对照，覆盖 06、07、13。** 假定用户指定同一科室、同一口径、同一已发布批次下的七八月总量，解释性备注可选。两期都具备可核对的总量才能判断是否提醒。授权始终有效，无写操作。其中失败专指暂时未取到数据。一次已经取得的有效数据不会被后续网络故障作废。若授权被撤销，应单独拒绝，不能沿用本例。

在内存中枚举每组调用顺序。下表数字是各规则会把多少种顺序当作“资料已齐”，不代表实际服务完成投递的次数。前一节用了项目真实方法，本节按相同的键模拟失败列表，再与另外两种判断规则和人工标注的交付条件对照。每次均假设正常结束且有答复。

| 同一组读操作 | 顺序数 | 按接口最后成败 | 任一次失败就不发 | 两月都曾成功 | 按本例交付条件应当可用 |
|---|---:|---:|---:|---:|---:|
| 七月失败，八月成功 | 2 | 1 | 0 | 0 | 0 |
| 七月一成一败，八月成功 | 6 | 4 | 0 | 6 | 6 |
| 七八月成功，另一接口的可选说明失败 | 6 | 0 | 0 | 6 | 6 |
| 七月成功，八月只给截断的明细 | 2 | 2 | 2 | 2 | 0 |
| 七月成功，八月是另一科室 | 2 | 2 | 2 | 2 | 0 |
| 七月成功，八月属于不符合要求的另一批次 | 2 | 2 | 2 | 2 | 0 |
| 七月成功，八月空列表且无完整性依据 | 2 | 2 | 2 | 2 | 0 |
| 七月成功，八月明确给出已核实的总量零 | 2 | 2 | 2 | 2 | 2 |
| 两个月均已核实 | 2 | 2 | 2 | 2 | 2 |
| 两次不同调用都只取得七月 | 2 | 2 | 2 | 0 | 0 |
| 合计 | 28 | 19 | 14 | 24 | 16 |

按接口最后成败有 11 次把资料不齐当成齐备，8 次漏掉符合条件的资料。只记录成功月份仍会把 8 次不合格结果当作齐备。数字来自有意设计的边界样本，不能据此推算真实失败率。

**可复用的信息。** [现有工具映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L506)保留模型可读正文中的来源信息，返回的元数据只有接口、是否截断和行数。[当前绩效来源](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L89)有月份和指标，未单列实际科室、报齐状态和批次。[两种筛选得到同一返回](research-comparison-identity.md#收藏这次分析时能否只看原结果还原查询条件)也说明无法从行内容倒推全部条件。

建议由提供正式报告的业务服务给出实际覆盖信息，明确本次统计期间、已核实的范围、指标、批次、总量与完整性，按用户所选的交付内容判断。任务执行成功、业务判断可用、是否达到提醒条件分别记录。若已有一个能返回两期总量和这些依据的业务接口，优先复用。无需给每个通用聊天任务预设必须使用的接口清单。

## 快速切换计划，弹窗会串内容吗（08）

[历史弹窗](../../web/src/views/MyPlansView.vue#L199)未把加载状态作为禁止关闭的条件，[通用组件](../../web/src/views/admin/AdminDialog.vue#L17)允许关闭。打开 B 时，[loadHistory](../../web/src/views/MyPlansView.vue#L135)会把标题改为 B 并重置列表，但 A 在途请求的成功、失败和结束回调都能继续修改同一批界面状态。[服务端](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L45)及[查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L78)仍按本人和计划取数。此处只复现了同一账号的两个计划之间显示错位。

用页面原函数，打开 A，关闭后立即打开 B。B 成功返回，随后 A 成功，最终标题为 B，列表为 A，点击原回复也会跟随 A 的记录。若 A 最后失败，B 的列表虽在，错误提示会优先显示。若 A 先回，B 尚未完成，加载状态已变成结束。

再分别用 A→B、A→B→A，每次打开都分配独立的合成记录。枚举全部返回顺序和每次成功或失败，分别为 2×4、6×8，共 56 种。以最后一次打开为准，失败则只显示它的错误，成功则只显示它的行。

| 内存对照 | 最终可见内容不符 | 最后一次仍在途时提前结束加载 |
|---|---:|---:|
| 当前页面函数 | 36 / 56 | 36 / 56 |
| 为每次打开编号，成功、失败、结束均校验当前编号与计划 | 0 / 56 | 0 / 56 |

两列情形可重叠，不能相加。穷举刻意让多次请求同时在途，不能用比例估算真实用户遇到的频率。

- **统一做法。** 计划历史、工作中心和看板各自为当前视图记录请求序号和筛选条件。切换、关闭、换账号时使旧读取作废。回包、错误和结束都检查。可以同时取消无用请求，但取消不承担正确性判断。参考[聊天本身的请求序号](../../web/src/views/ChatView.vue#L247)。
- **小范围做法。** 仅调整 `MyPlansView` 的弹窗。先用本地请求序号，关闭后忽略旧结果。A→B→A 时首尾是同一计划，只比较计划编号不够。
- **建议与验收。** 先修独立弹窗，第二个页面确有同样需求再复用。除上述 56 组，再测撤权、加载中关闭、错误重试和手机返回手势。用户不应被迫等慢请求结束才能切换。

## 编辑报告时哪些内容必须原样保留（16）

[上轮](research-results-files.md)已指出首尾空白会被去除。这次直接比较保存前后能否还原相同的文档格式。调用 [ScheduledReports.report](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L65)，用内存替身接受授权、附件登记和对象存储，读取实际传给存储的字节。每次使用独立的空附件位。

| 输入，␠ 表示一个空格，↵ 表示换行 | 交给存储的内容 | 影响 |
|---|---|---|
| Markdown，`␠␠␠␠A↵␠␠␠␠B↵` | `A↵␠␠␠␠B` | 12 字节变 7 字节。用项目同版 Markdown 解析器比较，缩进代码块变成带换行的普通段落 |
| CSV，`␠␠D01,7↵D02,␠9␠␠↵` | `D01,7↵D02,␠9` | 17 字节变 12 字节。第一列开头和最后一列末尾的空格消失 |
| 1,048,576 个 ASCII 字母再跟换行 | 只保存字母，接受 | 换成 1,048,577 个 ASCII 字母则拒绝，当前限制作用于去空白后的内容 |

分别用两种前两行的保存结果再作为新输入，得到的字节与首次相同，无法由保存后的文件恢复首次输入。原因是[取参方法](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L102)对文件名和正文都调用 `strip()`。[CommonMark 缩进代码块](https://spec.commonmark.org/0.31.2/#indented-code-blocks)与 [RFC 4180 第 2 节](https://www.rfc-editor.org/rfc/rfc4180#section-2)说明空格可能有语义。解析对照沿用[聊天排版设置](../../web/src/lib/chatMarkdown.ts#L3)，当前[定时附件只对 HTML 提供页内预览](../../web/src/components/TurnBlock.vue#L181)。

- **统一做法。** 将源文件、编辑草稿与安全预览分开。保存正文只判断是否全空白，并对未改写的 UTF-8 正文计量。正式更正另存并指出替代哪次发布。HTML 预览会[去掉链接与表单等](../../web/src/components/TurnBlock.vue#L50)，编辑器应从获准读取的源文件开始，禁止把预览页面反向保存成原件。
- **小范围做法。** 文件名继续规范化，只改正文读取及长度判断，保留现有单附件限制和下载校验。暂不建设通用在线编辑器。曾经丢失的字符没有依据恢复。
- **建议与验收。** 先保证未编辑的 Markdown 和 CSV 保存后按字节一致，超额明确拒绝。测试全空白、首行缩进、末尾空格、CRLF、恰好 1 MiB 与多 1 字节。若允许修改数值，应回到业务查询重新核实，不能沿用原报告的已核对声明。

## 看板上哪一天才是原来的计划日（18）

**计划改时区后，同一执行记录在两个入口能显示不同日期。** [登记时](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L134)已保存该期时区。[聊天回放](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L268)读该期值并交给[标签函数](../../web/src/lib/turn.ts#L145)。[计划历史查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L78)没有返回当期时区，[弹窗](../../web/src/views/MyPlansView.vue#L205)用的是当前计划时区。

将 `2026-08-31T16:01:00Z` 交给网页原函数。原期次在上海，聊天标为 9 月 1 日 00:01。计划后改为洛杉矶，同一条在历史弹窗标为 8 月 31 日 09:01。两个时刻都换算正确，但按界面显示的月份归档会分到不同月份。若按计划日查“昨日”，还要另外显示真正取数的业务日。纽约回拨日另测 `05:30Z` 和 `06:30Z`，2026 年 11 月 1 日的两个计划在当地标签都显示 01:30。

### 能排期的时区一定能显示吗

以 `2026-08-31T16:00Z` 为模拟时钟，调用 [ScheduledTasks.configuration](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L172)，每天当地 00:01。把 Java 返回的时区分别交给[计划日期函数](../../web/src/views/MyPlansView.vue#L50)和聊天标签。10 个输入均可在 Java 解析并计算下一期。

| Java 返回的时区 | 两个网页函数在 Node 22 的结果 |
|---|---|
| Asia/Shanghai、UTC、GMT、+08:00、Asia/Calcutta、America/Los_Angeles | 均能格式化 |
| UTC+08:00、GMT+08:00、UT+08:00、Z | 均抛出 RangeError |

其中输入 `GMT+8` 被 Java 规范化为 `GMT+08:00`，`GMT+0` 被规范化为 `GMT`。Java 采用 [ZoneId](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZoneId.html)，网页用 [Intl.DateTimeFormat](https://developer.mozilla.org/en-US/docs/Web/JavaScript/Reference/Global_Objects/Intl/DateTimeFormat/DateTimeFormat)。这组结果只证明本机两端所接受的标识集合不同，尚未覆盖手机浏览器及数据库持久化。

- **统一做法。** 看板按业务系统返回的统计期间选最新合格报告。计划时刻保留当期时区和可直接显示的偏移时间，发布时间另列。重复时刻加偏移。服务端在预览时回显规范化时区和下一期，前端遇到无法渲染的标识时显示准确的带偏移时间或明确标注 UTC。
- **小范围做法。** 单计划历史和最近一期各返回当期时区。聊天与计划共用有异常处理的格式化方法。没有业务期间时只写“原计划时间”，不按它推定数据月份。此法能改善显示，无法代替按业务期选报告。
- **建议与验收。** 先补两个现有入口。改时区后原期次不换日，未来期次使用新时区。同一时刻能跨入口对上，回拨时刻能区分，任一标识无法格式化也不能妨碍其他记录打开。

## 从业务系统打开失效的回复会发生什么（22）

现有[计划历史的原回复入口](../../web/src/views/MyPlansView.vue#L208)在有 `turnId` 时生成 `session + scheduled-执行编号` 的链接。这个条件在[绑定阶段](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L196)就可能满足。实际调用 [ScheduledChatHistory.project](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L33)，合成一段已写入的答复，状态为准备中、执行中时均不展示。成功且有匹配正文才显示带附件的回复，单有成功记录没有对应轮次时这组返回空。成功缺正文是边界输入，未证明正常执行会丢失正文。

[聊天打开链接](../../web/src/views/ChatView.vue#L302)找不到目标时设置“找不到这条原回复”。[检查新消息](../../web/src/views/ChatView.vue#L321)却只有在没有提示时才记住已读修订。只要本聊天还有其他已结束期次，[修订值](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L275)就可能持续不等于初始值 `none`。在允许定时任务、页面可见、聊天空闲等条件下，[轮询](../../web/src/views/ChatView.vue#L617)会反复请求整段聊天。

在内存先打开一次聊天，然后顺序运行 12 次检查。目标为 1 条可用回复或缺失目标，其他聊天记录固定。下表计的是历史读取次数，不含 12 次修订查询。

| 情形 | 实际读取完整历史次数 | 观察 |
|---|---:|---|
| 目标存在，修订始终为 r1 | 2 | 首次读取和首次发现修订 |
| 未指定目标，修订始终为 r1 | 2 | 同上 |
| 目标缺失，修订始终为 none | 1 | 没有变化，不重读 |
| 目标缺失，修订始终为 r1 | 13 | 12 次检查都重新读历史 |
| 同样缺失，仅在内存改成历史成功读取就记住修订 | 2 | 仍能提示找不到原回复 |
| 采用上述改法，第 4 次检查修订变成 r2 并出现目标 | 3 | 找到目标并定位一次 |

**反例。** 若只有正文到第 4 次历史请求才出现，修订一直为 r1，当前逻辑会等到第 4 次读取后找到目标。仅改修订记录的样本只读 2 次，未能找到。不能指望无限重读解决数据晚到，也不能只删提示。需明确何时可见、如何获知新修订以及何时允许手动重试。

- **统一做法。** 从院内入口按当前身份解析可访问的原报告或原回复。区分正在生成、可查看、旧件有更正和无法定位。未授权时不透露受限报告是否存在。把读取成功与目标定位分开。等待发布时按执行状态和修订变化刷新，正式更正要能改变可见修订。提供显式重试，保持既有[院内身份与链接边界](research-permissions-workspace.md#22-业务系统嵌入)。
- **小范围做法。** 先改现有原回复入口，运行中的期次给“查看进度”。本次历史请求确实成功且仍是同一聊天的最新请求时，记住修订，保留定位失败提示和重试按钮。只有无法确认是否发布时才有限重查。历史读取本身失败时不能标为已同步。
- **建议与验收。** 先让自身链接可靠再开放院内入口。覆盖运行中转成功、无此回复、撤权、切换聊天、回复晚到但修订未变、旧报告有更正。失效链接不能持续拉取全量历史，也不能悄悄定位到其他报告。

## 调研范围

基线 `c10dac5`。本机 JDK 21.0.2、[AgentScope 2.1.0-beta2](../../pom.xml#L34)、Mockito 5.14.2。直接调用项目已编译 Java 方法，模拟用户、时钟、历史、执行状态、业务返回、对象存储及结案接收端。对照的是工具调用结果、Java 发出的结案请求和投影。未运行 AgentScope 推理或执行实际 SQL。网页部分在 Node.js 22.13.1 通过 TypeScript 5.7.3 提取原函数，使用模拟请求、界面引用及 DOM，未挂载浏览器页面。Markdown 对照用仓库安装的 15.0.3 版。改法只在试验进程内对照。未访问实际用户、项目数据库、对象存储、业务系统或模型。
