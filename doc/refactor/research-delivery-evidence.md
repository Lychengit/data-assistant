# 条件监测、定时交付与知识证据调研

[返回总览](product-research.md) · [原始候选 06–10](product-improvement-proposals.md#06-条件监测)

基于 `c10dac5` 的代码、已有验收记录和下列官方资料。下文区分已实现的路径与建议行为。示例、异常推演和验收条件供选型，本轮未现场注入故障、运行模型或重放用户任务。

**建议先答清两个问题。** 任务为什么算交付成功？回答中的每项结论依据哪段原文？先做 07 的文件核验与 09 的证据定位，可以分别改善 08 的消息提示、06 的条件报告和 10 的版本对比。工作中心可以先用现有执行记录独立上线。

## 06 条件监测

> 每天 8 点检查昨日门诊人次。比上周同一天下降超过 20% 才提醒我。

**现状与借鉴。** [调度扫描](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskJob.java#L20)调用[期次登记](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L226)，登记和推进下次时间在同一事务里，支持补最近一期或逐期补跑。[计划参数](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L194)保存自然语言指令、时间与补跑策略，未单独记录观测值、比较规则和是否已提醒。仅在指令中写“没异常不要打扰”，每次仍会走 Agent 轮次，正常收尾还要求有答复。[Power BI 数据告警](https://learn.microsoft.com/en-us/power-bi/create-reports/service-set-data-alerts)在数据刷新后检查数值阈值，值未变化不重复告警。这里可借用“新数据才检查”，并区分业务事件时间和任务运行时间。

**统一方案。**

1. 创建和修改时由模型提出检查条件，程序核实是用户有权使用、可做此项比较的只读指标。用通俗语言回显范围、单位、比较期间、严格大于还是大于等于、何时再次提醒。已排期次保留当时的条件版本。普通计划仍按话术选技能，监测条件不绑定个人技能 ID。
2. 按期次的计划时间和业务时区确定“昨日”与对照日。补跑周一任务仍查周日。复用 01 的分析能力或专用业务读接口，要求同时给出数据截至时间、范围、可比性和两期数值。当前[医生演示接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L96)只有月份，无法直接证明昨日是否下降。
3. 先由程序判断确定的数值条件。持久化本次检查结果和所用数据版本。仅在命中且应提醒时进入解释和报告生成，优先沿用同一批证据。要求判断“医保政策是否有实质变化”时，先看资料版本有无变化，再决定是否调用模型。
4. 按账号、计划修订、受监测对象和业务期间区分提醒，重复领取同一期不重复投递。持续越限可选首次提醒或按间隔提醒，恢复正常只针对已通知的异常。保留判定和投递两个事实，不能因报告生成失败把异常标为已通知。

**接入限制。** [网关身份校验](../../gateway/src/main/resources/com/djzy/assistant/gateway/scheduled/ScheduledGatewayMapper.xml#L6)只允许准备阶段在 `starting` 下访问准备入口，正式业务读取要求 `running`、执行凭据和已绑定会话。当前[启动顺序](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L703)已先准备运行时。若希望未触发时不花模型费用，需要把后台只读检查安排在身份、会话绑定和运行登记完成之后、模型调用之前，复用现有续期、授权和截止时间。检查过程中不持有数据库行锁，不扩大准备阶段权限。未触发要有独立的检查完成记录，免走“必须找到聊天答复”的判断。

| 业务数据 | 建议行为 | 如何验收 |
|---|---|---|
| 上周 100，本次 80 | 正好下降 20%，不提醒 | 任务记录可见，原聊天无空消息，也无解释模型调用 |
| 上周 100，本次 79 | 命中，按策略提醒 | 重复扫描同一数据只出现一次通知，报告仍按 07 核验 |
| 基期为 0、两期范围不同 | 不可比较 | 不补零，不报 100% 下降，不计为恢复 |
| 数据晚到或读取失败 | 在约定时限内重查，到期明确失败 | 不沿用昨日数值，不阻塞未来所有期次 |
| 同一人被撤权 | 按当前身份停止读取和新投递 | 不能用先前保存的条件绕开业务数据范围 |

**小范围方案与取舍。** 先在一项已有完整数据的月度指标上使用固定只读查询，支持一个比较期、一个阈值、一次提醒。实现较小，仍要处理缺数和重复领取。统一方案可延伸到多指标与资料变化，但涉及期次状态、界面和恢复逻辑。建议先定持续越限是否重复提醒、数据迟到多久放弃、本期补跑是否仍值得通知。

## 07 定时任务交付检查

> 要求生成 HTML 周报，用户却只收到一句“已完成”。应当怎样判定？

**决定结果的环节。** 下表按实际调用链列出代码能证明的条件。漏调用附件工具后仍可能判成功是可达路径，未据此断言某次历史任务发生过漏发。

| 阶段 | 当前行为 | 建议补上的判断 |
|---|---|---|
| 创建与修改 | [任务参数](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L194)和[登记期次](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L132)保留指令与修订号，附件要求在文本中 | 将用户明确要求的交付形式、格式和必要来源随该期固定，修改只影响按新修订生成的期次 |
| 正常结束 | [结束事件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L1015)可记录观察到正常结束。[收尾](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811)检查超时、拒绝、错误和工具失败，再查[最后一次工具之后的非空文本](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L20) | 未尝试保存附件时不会产生保存工具错误，需额外核实本期实际文件。业务结果、知识原文同样需要核对对应成功依据 |
| 重启恢复 | [过期轮次恢复](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L302)先处理写入不确定，再凭已观察完成和已持久答复认定成功。另有恢复确认和[有限重领](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L237) | 两个成功入口调用同一个交付检查。已有业务写入未核实时不重做，缺文件也不能触发整轮重跑 |
| 下载与回放 | [附件登记和下载](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L65)、[聊天投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L61)和[附件查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L281)将报告与本期期次关联。公开下载要求本人且期次已成功 | 成功前由可信服务按期次和当前处理资格核实已登记对象。用公开下载验件会陷入必须先成功才允许读的循环 |

**借鉴与统一方案。** [AWS Step Functions 的 Choice](https://docs.aws.amazon.com/step-functions/latest/dg/state-choice.html)示范先确认字段存在，再比较其值或走默认分支。这里可以复用同样的判断顺序，直接在现有期次流程内处理，不需要引入工作流服务。

- 普通提醒验正文。业务查询区分有结果、明确无数据、部分返回和未获授权。知识问答区分 09 的原文证据、只有判断和检索失败。若用户允许“查不到请说明”，如实报告无结果可完成。若明确要求有原文的报告，缺依据要说明未满足哪一项。
- 文件先查期次归属、修订、附件记录和实际对象，再核对格式、大小及基本可读性。当前报告工具每期一个附件，限 1 MiB UTF-8 文本，扩展名为 HTML、MD、TXT、CSV 或 JSON。现有扩展名和非空校验无法证明内容准确或格式有效。PDF、XLSX 要另有真实生成能力才能承诺。
- 建议保留业务写入状态和交付检查结果两个字段。对象存储暂时不可用先标“附件待核实”，恢复时只查原记录和原对象。确认缺件后优先提示用户，若要自动补交，须有原始依据、当前授权和明确次数上限。只生成缺少的文件，避免再执行已有业务写入。原有[写回执优先级](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)和确认恢复继续有效。
- [一次性计划删除条件](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L311)目前仅排除等待确认与写结果未知。如新增非终态，必须同步检查此处、[后续期次领取条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L150)及聊天投影。建议临时核实仅限本期、设置截止时间，不能永久挡住周期任务。其余已结束的一次性任务仍自动移除，执行记录可回查。

**小范围方案与取舍。** 推荐先加可选附件格式，正常结束和恢复共用最小检查。缺 HTML 时保留文字并明确报缺件，先不自动补交。该选择暂时不判断报告中的数字或来源是否正确，后续分别接 03 和 09。统一方案还需给各业务工具定义可以直接核实的结果。

**验收与待定。** 比较仅有文字、保存工具失败、上传后在登记前退出、登记后在发布前退出、存储超时、回执未知、发布后本人可下载及其他账号不可下载。两个完成入口对同一事实应给出相同结论。待确认缺件后能否自动补一次，以及失败时文字应如何展示。

## 08 个人工作中心

> 手机切到另一个聊天后，怎么找回已经执行完、计划也自动消失的那份日报？

**现状。** [聊天页](../../web/src/views/ChatView.vue#L320)在当前聊天可见且空闲时检查更新。[我的定时任务](../../web/src/views/MyPlansView.vue#L175)从活动计划进入[单计划历史](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L44)，而[一次性计划](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L311)在结束后会被删除。结果仍可通过对话调用 [scheduled-task.history](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L58) 找回。[已有服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L78)和[查询](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L84)按本人账号主键读取执行表，不依赖计划仍然存在，支持跨计划按时间和执行编号向前翻页。网页缺少直接进入这份记录的入口。

**借鉴。** [ChatGPT Tasks](https://help.openai.com/en/articles/10291617-scheduled-tasks-in-chatgpt)将对话操作、集中管理和推送偏好分开。可把“离开原会话后能找到”和“关闭应用也会收到提醒”作为两项单独验收的功能。[浏览器通知](https://developer.mozilla.org/en-US/docs/Web/API/Notifications_API/Using_the_Notifications_API)需要安全上下文及用户许可，应在主动操作后请求。移动端还要验证 Service Worker、推送订阅和系统后台行为，不能用页面轮询承诺离线送达。

**统一方案。** 入口放在聊天列表旁，手机和桌面共用。优先展示“待我处理”和“最新结果”，再按任务、过往执行、报告、失败筛选。按以下责任划分，保留原聊天作为交付位置。

- 执行记录负责业务状态。读取本人记录后，沿用[原回复定位](../../web/src/views/MyPlansView.vue#L208)，用 `sessionId` 和 `scheduled-<runId>` 找到聊天中的展示轮次。没有可见答复时显示可解释的原因，没有原聊天时仍可看有权访问的执行摘要。
- 工作中心只存每个账号对具体事件版本的已读位置，不复制私聊正文。待确认、待核实不因已读而解除。同一期从待确认变成已完成后应再次提示，旧设备迟到的已读回执只能向前推进，不能替用户读掉新状态。若仅凭计划修订号，无法区分同一期的多次状态变化。
- [网页历史授权](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L81)、会话归属、[报告下载](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L286)各自复核。当前报告按本人及成功期次查询，管理计划的权限与读取之前的历史报告要分别确定。列表、总数和详情必须遵循对应的可见范围。外部通知只提示有更新，用户打开后重新鉴权，不在锁屏展示医生数据或报告正文。

**小范围方案与取舍。** 推荐先在计划页加“全部执行”和待处理数量，网页沿用历史授权并复用分页查询。数量由服务端按完整授权范围统计，不能只数当前一页。只读查询即可解决跨会话找回，暂不新增未读表或推送渠道。统一方案还需处理状态版本、跨设备已读和通知偏好，适用于管理多类待办。

**验收与待定。** 一次性计划结束、手机切换聊天、同一时刻多期翻页、查到旧记录后权限变化、同名账号重建、打开待确认项和两个设备先后已读。先确认是否需要主动通知到应用外，以及关闭计划功能后是否仍可查历史结果。

## 09 原文定位

> 回答引用同一份制度的第 3 页和第 17 页，我想知道“上限调整到 500 元”具体出自哪里。

**现状。** [知识库返回](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L186)有版本对应的 `documentId`、原文、位置和本次检索内的证据号。[关系检索](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L125)还将实体、关系与证据编号关联。[工具适配器](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L236)提取自动来源时只给出文件名和 URL，[聊天端](../../web/src/lib/turn.ts#L123)按 URL 合并，再到[原件预览](../../web/src/views/KnowledgeSourceView.vue#L27)。模型有机会看到不同片段，用户的来源卡却只能打开同一份文件。

**借鉴。** [NotebookLM 的引用](https://blog.google/innovation-and-ai/technology/ai/notebooklm-google-ai/)支持回到具体引文核对。[W3C TextQuoteSelector](https://www.w3.org/TR/annotation-model/#text-quote-selector)用原句和前后文区分重复文本。可在确定原件版本和页码后借此缩小范围。相同句子仍有多处匹配时只展示能确定的位置。

| 格式 | 目前能可靠获得什么 | 推荐定位方式 |
|---|---|---|
| PDF | [PageIndex 适配](../../pageindex-service/app.py#L429)读取引用页，从页首按剩余预算摘录，可能在关键句前截断 | 先定位原件页，再核对原句和上下文。仅有页码时只跳页，不能假设有精确坐标 |
| XMind | [解析器](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/XmindParser.java#L54)保留原节点与层级，[转换时](../../pageindex-service/structured_index.py#L29)只把标题路径与备注交给检索树 | 建索引时保留内部块到原画布和节点的对应。相同标题不能当唯一编号，无法确定则退回原件 |
| Markdown | [结构化索引](../../pageindex-service/structured_index.py#L63)的内部页码表示文本块，XMind 亦如此 | 使用原件中的标题层级、段落范围和引文。没有可靠范围则只提供标题或文件 |
| 关系及实体 | 有支撑片段时可由 `evidenceIds` 追溯，关系描述可能是组件判断 | 展示支撑关系的各条独立出处。无法核对原句时不将生成的描述标成原文 |

**统一方案。**

1. [证据号](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L98)每次检索从 `e1` 开始。由平台标识本轮、工具调用与局部证据号，给模型一个可引用的短编号，映射回可信的资料版本和实际位置。两次检索的 `e1` 分别编号。回答可将一句结论对应多处证据，渲染前核对编号是否来自本轮。普通文件仍可展示为“检索来源”。
2. [实时事件](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L71)、[历史回放](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L224)和定时报告保留到同一证据的受控入口。持久化定位信息要能跨索引重建复用，不能只存组件内部块号。若要在报告中展示完整原文，需另行明确下载后的可见范围，不能靠原文链接撤权收回用户已有的附件。
3. [当前检索](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L24)要求有效版本。[原件入口](../../management-service/src/main/java/com/djzy/assistant/management/web/KnowledgeSourceController.java#L26)重新检查库权限和删除状态，排除待发布版本，仍可读取有权访问的历史原件。旧回答应标示当时版本，不能自动替换成最新原文。撤权后新请求不得从摘要缓存、未鉴权的 URL 或高亮预览泄露原文。
4. 沿用[原文状态](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L153)。只有判断、缺失来源、没有命中分别提示。已有部分原文但标记截断时，仅能引用实际取得的部分，关键句缺失要继续查或明确证据不足。程序可以核实“引用存在”，结论是否得到引文支持仍需用业务样本复核。

**小范围方案与取舍。** 先让工具元数据和来源卡按原件版本与 PDF 页码展示位置，点击后在鉴权预览页打开对应页。只改页面无法找回适配器丢掉的页码。推荐保留该步骤并逐步补齐统一方案，只有后者才能回答“哪一句用的哪一条依据”。

**验收与待定。** 同一文件两页、同一页两处同一句、两次检索各有 `e1`、多篇关系证据、虚构编号、关键句被截断、旧版本重建、权限撤销和历史报告回看。分别记录能打开正确位置的比例与引文实际支持结论的比例。待决定首期只跳 PDF 页，还是同时提供带原句的逐条引用。

## 10 资料变化与多模态理解

> 制度更新后，哪些条款改了？某项金额变化能否同时打开新旧依据？扫描页或图片没读到时如何提示？

**现状。** [版本切换](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeVersioning.java#L15)在同一事务里将同组的旧版转为历史、新版转为有效。[历史索引](../../knowledge-service/src/main/resources/mapper/KnowledgeVersionMapper.xml#L18)会进入清理流程，按当前有效版本检索不适合比较两版。能打开历史原件不等于能让检索组件同时查询两版。两份文件进入平台的时间也不能直接当成制度生效日。

**借鉴。** [Acrobat 文档对比](https://helpx.adobe.com/acrobat/desktop/share-and-review-documents/review-documents/compare-documents.html)可以只比较文本，对扫描件可分别处理文字与图形后汇总。[本地 PageIndex 0.8.3](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/README.md)面向文本型 PDF，不能据此推断已能理解扫描页或流程图。[OCRmyPDF 的说明](https://ocrmypdf.readthedocs.io/en/latest/cookbook.html)也指出额外导出的 OCR 文本不含原本已有文字或被跳过的页面。若直接拿它作混合 PDF 的全文比较，可能误报整段删除。

**统一方案。**

1. 首先支持用户选择同一资料下两个有权读取的版本。自动检查只在版本切换提交后执行，按资料组、旧版、新版与解析规则版本记录比较结果。重建相同原件不发变化通知。A→B 结果晚于 B→C 返回时仍只能写回 A→B，不能替代后者。
2. 知识库服务复用已解析的原件内容和 09 的定位方式。必要时按版本重新读取原件，避免依赖待清理的旧索引。原文、段落边界与版本标识一起保留，清理页眉、换行、页号等只作用于比较副本，保留正负号、百分号、单位、日期和表头。按章节、条款编号、标题和相邻内容匹配，再比较段落，区分移动、编辑、新增、删除和无法对齐。
3. 两边都能可靠读取时给出并列原文和出处。新增或删除需要核对另一版相应范围确实完整，搜索未命中不能当成删除。任一侧被删除、撤权、无法解析或存在未识别页面时，停止展示受限内容，标明可比范围。比较结果和摘要本身也包含旧版信息，查看或投递时要复核两边权限。
4. 先用程序算出可核实的差异。用户要求解释影响时，再将相关段落及上下文交给模型，区分“文字改了”和“制度适用范围改变”的推断。跨文档政策对照还需确定机构、适用期间和文档效力，不能仅凭上传时间自动排优先级。需要订阅时接 06，按版本对去重，避免每次定时任务都让模型重读全文。

**多模态边界。** [H-18 页内图片识别](knowledge-components-research.md#pdf-页内图片识别h-18)继续暂缓。本次只记录如何评估，不启用云端识别，不改变现有索引条件。

| 输入 | 可先复用 | 若后续启用，怎样核实 |
|---|---|---|
| 文字与扫描混排的 PDF | 原件、逐页原生文字与页码 | 仅对缺失区域补 OCR，按页合并去重，区分跳过、空白和识别失败。保留原页供查验 |
| 复杂表格、图表和流程图 | 原页及图形所在区域 | 先核对标题、单位、行列头、图例、箭头方向，再展示识别或模型推断。缺单位、表头错位或模糊数字禁止直接作金额变更依据 |
| XMind 图片与附件 | 原包内引用、画布和节点 | 先确认附件存在及格式允许，再按需读取对应资源，限制解压总量与嵌套。附件路径只能证明有关联，不能证明读过正文 |

**小范围方案与取舍。** 推荐先按需比较一份文字制度的两个版本，提供可直接核对的新旧段落，首步无需模型调用。自动通知、多文档判断、识图与识别缓存各自有额外成本和权限边界，可分别决定。若后续启用识别，记录解析器版本、识别覆盖范围、每页耗时、费用和外发范围，不默认发送原件给外部服务。

**验收与待定。** 将“500 元”改成“5000 元”、仅换页、条款顺序对调、整段删除、两版同名、扫描页未识别、历史索引已清理、连续替换及旧版访问权丢失分别验证。用人工标记样例统计漏报、误报和无法核实的比例。待决定仅跟踪条款文字，还是也跟踪版式与图片变化，以及是否需要自动订阅。

## 第二轮调用核对

**实验条件。** 仓库基线 `c10dac5`，下列受测源文件与该提交一致。使用 JDK 21.0.2 的 JShell 从标准输入运行，沿用本地 Surefire 测试依赖与 AgentScope 2.1.0-beta2。核对 Java 类加载位置为相应模块的 `target/classes`，用 `javap` 比对关键方法的调用与当前源码。未重新构建。前端用 Node 22.13.1 与项目 TypeScript 5.7.3 在内存编译当前 [turn.ts](../../web/src/lib/turn.ts#L79)，调用导出的 `newTurn`、`applyEvent`。所有输入均为合成样本，未连接数据库、对象存储或外部服务，未启动项目、登录账号或调用模型。

### 07 有文字回复但缺少约定文件

**方法。** 给任务指令填写“生成 HTML 报告”，模拟已保存的轮次 `scheduled-r`。实际调用 [ChatService 正常结束](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L811)和[过期后核实](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L302)，经 [hasAnswer](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L20)判断。Mockito 提供会话历史、运行监视及结案调用的替身，记录传给 `ScheduledTasks.settle` 的目标状态。正常结束设定为无超时、无拒绝、无运行错误或工具失败。恢复场景设为已观察完成。两者都没有保存报告的工具调用或文件证据。

| 入口与合成历史 | 有末条答复 | 实际请求结案状态 |
|---|---|---|
| 正常，只有一句“HTML 报告已完成” | 是 | `succeeded` |
| 正常，有正文，最后一个事件是工具调用 | 否 | `failed` |
| 正常，最后一个工具之后只有空格 | 否 | `failed` |
| 正常，普通工具之后声称 HTML 已完成 | 是 | `succeeded` |
| 恢复，只有上述非空正文 | 是 | `succeeded` |
| 恢复，相同正文，另设业务写入结果未知 | 是 | `outcome_unknown`，写入核实优先 |

另向 [ScheduledChatHistory.project](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L33) 传入同一段正文及不同的模拟执行记录。运行中不显示该轮。成功无附件时得到 `token → scheduled → done`，有附件编号及文件名时才在 `done` 前加 `artifact`。失败即使有附件编号，也只加 `error`。前端分别输入正文、可选的定时附件事件和结束事件，两组状态均为 `done`，仅有附件事件的一组产生 `scheduledReport`。

**结论与边界。** 两个入口确实都会在上述条件下请求成功。数据库还有[本次领取、写入状态等判断](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L248)，实验没有写库，也未测试真实上传、下载或模型漏调概率。建议先给任务和期次记录约定的附件格式，两个成功入口共用核实逻辑，发布前核实本期文件。保留业务写入结果未知的优先级，禁止因缺报告而重发业务写入。

### 09 同一份文件的两条证据如何变成一张来源卡

**方法。** 构造成功的 `knowledge.search` 工具结果，将两个不同的 UUID 记为 A、B，文件名均为 `policy.pdf`，模拟第 3、17 页及片段号。实际调用 [PlatformToolAdapter.metadata](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L229)。再独立向[前端事件处理](../../web/src/lib/turn.ts#L123)输入带位置的模拟工具事件，检查前后两处各自保留什么。下表的两列分别来自独立输入。

| 输入 | Java 自动来源元数据 | 前端 `knowledgeSources` |
|---|---|---|
| 同次检索，A 第 3、17 页，编号不同 | 1 条，只保留名称和 URL | 1 条，只保留名称和 URL |
| 同一轮两次工具事件，各返回 A 的不同页，都叫 `e1` | 此组合仅测前端 | 1 条 |
| 同名文件 A、B，各有一页 | 2 条 | 2 条 |
| 普通片段指向 A，关系来源同时指向 A 和 B | 合并为 2 条 | 此组合仅测 Java |
| 把同一来源地址改为 `/sources/<A>#page=3` | 无来源项 | 0 条 |
| 只有组件判断，片段列表为空 | 无来源项 | 此组合仅测 Java |

**结论与边界。** Java 样例中 `metadata.content` 与传入的模拟正文始终相等。丢失页码的是自动来源列表。本轮没有调用模型，无法据此证明模型实际读到了哪些文字或结论是否成立。直接把页码拼到 URL 上会在两处现有校验中被丢弃。建议保留原件 URL 校验，独立传递版本、页码或节点、工具调用及片段编号。按位置区分证据，通过鉴权后由预览页处理跳转。还需联调实时事件、历史回放、重建后的原件和撤权后的访问。

### 06 补跑时“昨日”是哪一天

**方法。** 实际调用 [ScheduledTasks.enqueue](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L226) 与 Spring 的 Cron 计算，用内存回调代替数据库事务。Mapper 提供同一个到期计划和模拟数据库时钟，插入返回 1。记录传给 `insertRun`、`skipped` 和 `advance` 的时间。每组独立调用一次。样例均为 2026 年 12 月，上海时区，计划每天 08:00，最早未处理时间为 10 日 08:00。

| 模拟扫描时间 | 补跑策略 | 登记期次 | 下一次 | 跳过区间起点 |
|---|---|---|---|---|
| 13 日 07:59:59 | 最近一期 | 12 日 08:00 | 13 日 08:00 | 10 日 08:00 |
| 13 日 08:00:00 | 最近一期 | 13 日 08:00 | 14 日 08:00 | 10 日 08:00 |
| 13 日 09:00:00 | 最近一期 | 13 日 08:00 | 14 日 08:00 | 10 日 08:00 |
| 13 日 09:00:00 | 逐期补跑 | 10 日 08:00 | 11 日 08:00 | 未调用 |

**应用。** 最后一组如按当天日期解释“昨日”，会查 12 日。按补跑期次应查 9 日。建议监测接口显式接收按计划时区算出的业务期间。此处仅验证期次与推进时间的计算，未执行指标查询，也未验证真正的锁竞争、提交、去重或补跑投递。

### 08 跨计划翻页是否依赖活动计划

实际调用 [ScheduledTasks.history](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L78)，省略计划编号，每页 1 条。Mapper 替身提供不同计划的两条执行记录。第一页返回较新记录，以本页执行号作游标。第二页返回较早记录，下一页游标为空。替身调用顺序为 `historyPage → historyCursor → historyPage`，未查询活动计划。换账号后让替身返回找不到游标，服务抛出 `InvalidPlan`，未继续读取下一页。

**应用与边界。** 网页可以复用这个分页方法及已有网页授权检查。实验核实了服务对游标和空结果的处理。跨账号不可读还依赖[实际 SQL 按账号过滤](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L84)，此处没有执行 SQL，不能据此宣称跨账号隔离或删除计划后的完整流程已通过验收。

### 10 XMind 解析结果相同，能否判定资料没有变化

**不能仅靠解析后的 JSON 判断附件内容是否改变。** 两个测试包里，同一路径上的资源字节不同，解析结果却完全相同。反过来，资源改名而内容相同，也会导致解析结果不同。

**方法。** 使用 `knowledge-service/target/classes` 中的 [XmindParser.parse](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/XmindParser.java#L22)。在内存中用 ZIP 构造四份简化 XMind 样本，各含 `content.json` 和一个资源条目。画布、节点 ID 与标题固定，原始备注为 `limit 500`，节点引用为 `xap:resources/image.png`。资源用三字节标记模拟，只验证解析器读取了什么，不作实际图片解码。将每个输出解析为 JSON 树，与基准包逐项比较。

| 对照包只做这一项改动 | 实际解析结果 | 能据此判断什么 |
|---|---|---|
| 资源字节由 1、2、3 改为 4、5、6，路径不变 | 树相同，均保留同一资源路径 | 当前结构输出无法发现这次资源内容变化 |
| 资源及引用改名为 `other.png`，字节不变 | 树不同 | 能发现引用变化，不能推断图片内容变了 |
| 备注由 `limit 500` 改为 `limit 5000`，资源不变 | 树不同，保留节点 ID 和新备注 | 可以取出同一节点的新旧文字，仍需按版本独立核对 |

另调用 [KnowledgeVersioning.activateIfReady](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeVersioning.java#L15)，用 Mapper 替身记录方法顺序。未就绪时仅调用 `lockReady` 并返回假。就绪且两次更新各影响一行时调用 `lockReady → retireCurrent → activate` 并返回真。旧版退出或新版启用任一返回零行都会抛出 `IllegalStateException`，其中旧版未退出时不会调用新版启用。此处直接构造服务，没有运行 Spring 事务、SQL、提交或回滚。

**应用与边界。** 文字对比只能报告“可比文字未变化”，并提示附件是否已核对。若需判断资源字节变化，可在有权访问两版原件时，按对应节点和资源引用读取原包中指定条目，分别比较内容摘要。路径变化、字节变化与业务含义变化需分别说明。即使字节变了，也不能直接断言流程图规则变了。若后续订阅变化，只在版本切换成功提交后处理。以上验证限于现有解析与切换逻辑，版本差异分析、资源比对、图片理解和自动订阅均未实现。
