# 交互结果、报告、个人看板与聊天文件调研

[返回总览](product-research.md) · [原始候选](product-improvement-proposals.md) · [统计与范围](research-analysis.md) · [定时交付](research-delivery-evidence.md#07-定时任务交付检查)

四个场景都要回答“这批数是怎么得出的”。业务查询可以重新授权后执行，个人上传的文件可能已经删除，已交付的报告还要保留原貌。建议让它们共享来源、时间、口径和完整性说明，各自管理访问与保留期限。

## 02 交互式查询结果

> “8 月下降最多的是哪几个科室？”用户点开一个科室，看该科逐医生的变化，再切回原来的排名。

**当前限制。** [网页](../../web/src/components/TurnBlock.vue#L61)支持 Markdown、来源、算式和图像等内容，[渲染器](../../web/src/lib/chatMarkdown.ts#L3)禁用原始 HTML 并只显示模型图片的说明。[实时工具结果](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L71)和[历史工具结果](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L224)投影了状态、大小和知识来源等信息，未提供可继续查询的结构化表格。仅加一个前端表格组件，历史重开后仍缺少可信查询条件。直接把全部工具原文发送给浏览器也会扩大暴露范围。

**成熟做法。** [Power BI](https://learn.microsoft.com/en-us/power-bi/create-reports/desktop-drillthrough)可带筛选条件从汇总转向明细，[Metabase](https://www.metabase.com/docs/latest/dashboards/interactive)支持点击图形更改过滤条件。[ECharts 数据集](https://echarts.apache.org/handbook/en/concepts/dataset/)允许图表复用同一数据集，[TanStack Table](https://tanstack.com/table/v8/docs/guide/pagination)可将分页交给服务端。[现有前端依赖](../../web/package.json#L13)以 Vue 3、路由、图标和 Markdown 为主。简单表格可直接写在现有组件内，复杂排序、键盘操作和图表增多后再衡量依赖及移动端加载成本。

**统一方案。**

1. 业务服务返回适合展示的列名、类型、单位、两期范围、数据截至、统计粒度、完整性、合计和可执行操作。需要继续查询时，平台为本轮已授权的只读结果记录受控引用，绑定账号、会话、工具调用、目标接口和已校验条件。实时与历史均能拿到同一个引用。模型传回的任意链接或 HTML 不能成为执行入口。
2. 打开结果时按当前身份核对归属与资格。点科室只增加允许的筛选，固定原来的指标、两期、统计规则和其他条件。服务端重新通过网关和业务范围校验。只允许已声明的读操作，不能借刷新重放写接口。返回上一级时保留滚动位置、排序及原条件。
3. 图表与表格读同一份值和单位。时间连续用折线，科室变化用带正负方向的条形图。只有分类互斥且覆盖完整时再画占比。没有完整维度数据时明确“只展示前十”，不把前十占比标为全院占比。手机先显示指标、方向、时间和明细入口，宽表单独横向滚动。
4. 调整显示方式只在前端完成。跨页排序、全量筛选、重新汇总和导出交给业务服务。先对完整集合排序，再按稳定唯一键续页。保留“当时回答”时间和“重新查询”时间。数据变更后不能还原旧结果时明确提示，不能用新的名单解释旧数字。
5. 保留来源、查询条件与数据副本是不同的选择。若只保留最少的条件和汇总，打开旧卡片只能按最新数据再查。确需逐行重现历史数据时，由业务侧提供有保留策略的快照或时点查询。引用过期、撤权、来源不再可用和正常空结果的提示各不相同。

**小范围方案，建议先做。** 在一个两期分析接口上返回科室表格、完整性、数据时间与按科室查明细。先让结果卡在实时和历史中都能打开，不做任意维度图表编辑。现有绩效接口有行数上限，仅在同口径、同范围且字段足够时可作明细来源。任意日期开方需要[新的事实来源](research-analysis.md#01-怎样复用固定主查询做跨期分析)。

**验收与取舍。** 第 2 页有更高的值时，全局排序须能将其排到第 1 页。检查同值排序、图表切换、连续翻页、筛选后返回、手机触控、断线回放、他人复制引用和授权收窄。优先确认“允许按当前数据重新查”能否满足日常需要，再决定是否保留历史明细副本。

## 16 报告编辑器

> 用户只想把“原因分析”改得更保守，保留表格、原始数据和手工修改，重新导出一份周报。

**当前限制。** [定时报告](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L26)每期只保存一个不超过 1 MiB 的 UTF-8 文本附件，支持 HTML、Markdown、TXT、CSV 和 JSON。[网页预览](../../web/src/components/TurnBlock.vue#L40)会移除若干活动元素并限制资源加载，使用[隔离框架](../../web/src/components/TurnBlock.vue#L183)展示。预览层限制不能保护用户下载后在别处打开的原文件。定时附件也缺少段落编号、人工编辑与数据来源之间的对应关系。

**借鉴。** [Canvas](https://openai.com/index/introducing-canvas/)让用户选择局部内容再改写和回退。[HTTP If-Match](https://developer.mozilla.org/en-US/docs/Web/HTTP/Reference/Headers/If-Match)可以阻止旧副本覆盖新编辑。项目已有数据库时，采用版本条件更新也能做到同一件事，无须再维护两套冲突判断。

**统一方案。** 原期次交付件保持不变。用户从有权读取的报告新建个人草稿，段落、表格和来源分别标识。旧文件没有段落结构时先给只读预览，允许用户选择文字复制到草稿，不静默猜测公式。用户选中段落修改，模型只收到必要上下文，先显示差异再接受。保存时核对当前账号与草稿修订，发生冲突保留双方更改供处理。恢复旧版生成一次新修订，避免丢失手工修改。

- 关联数据有变化时，用户可以单独刷新数据并再次确认相关结论。人工更改数字只作为人工值呈现，不能沿用原核实标识。生成新报告不更新原任务成功状态，也不重新调用有副作用的工具。
- 后端按受控模板生成静态 HTML，继续使用[隔离预览](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Elements/iframe)。下载文件同样需要处理外部请求、脚本和敏感信息。CSV 中不可信文本须防[电子表格公式解释](https://community.owasp.org/attacks/CSV_Injection)，同时保留真实负数的数值语义。
- 需要原生 XLSX 时可评估 [Apache POI 流式写入](https://poi.apache.org/components/spreadsheet/how-to.html)，仍需管理临时文件、并发和行数上限。PDF 另测字体、分页、图表及外部资源。二进制输出应单独验证文件结构和下载权限，不能更改后缀冒充。文件生成、可取回和内容正确按 [07](research-delivery-evidence.md#07-定时任务交付检查) 分开核验。

**小范围方案。** 从原答复选一段生成替换建议，用户确认后另存 Markdown 或静态 HTML 副本。沿用现有下载与预览组件，普通聊天另需用户文件归属和读取入口，不占用定时任务唯一附件。若只需要改措辞，先支持复制修订文本，连新增存储也可以延后。

**验收与待定。** 验证只改选中段、双设备同时编辑、撤回、手改数值、导出超限、删除草稿、源数据失权和模板内容安全。先看用户最常要求的是改文字、换格式还是重算数据，这三种操作的成本与授权要求不同。

## 18 个人看板

> 用户想每天打开页面就看到本人有权查看的门诊量、前期对比和数据截至时间，不想每日收到相同聊天消息。

**借鉴与现状。** [Power BI](https://learn.microsoft.com/en-us/power-bi/connect-data/refresh-data)区分数据源、模型和图形刷新。[Metabase](https://www.metabase.com/docs/latest/dashboards/filters)可以为过滤项设置必填与默认值。项目已有[对话入口](../../web/src/views/ChatView.vue#L320)和[计划管理](../../web/src/views/MyPlansView.vue#L151)。复用 [04 的分析条件](research-skills-quality.md#04-常用分析与组织标准方案)和 02 的结果展示，比为每张卡建一条聊天计划更适合主动查看的场景。

**统一方案。** 卡片保存本人选择的查询模板、固定或相对期间、展示方式及必要筛选。进入页面时按业务时区解释“上月”，只请求可见的卡片，合并同一账号和相同条件的并发请求。对每个数据源同时显示数据截至时间和本次查询时间。用户手动刷新不代表源数据已更新。跨卡筛选只作用于声明支持该字段且语义相同的卡片，其他保持原值并提示。

- 默认按需读取，只读刷新不重复调用模型。若启用缓存，先重新检查权限，按用户、范围版本、业务条件、口径与数据版本隔离。权限变化无法可靠感知时放弃复用，严禁失败时退回越权旧值。
- 失败卡片单独说明原因和上次成功时间。失权时隐藏值及可泄露的筛选选项。用户点击“超过阈值通知我”才进入 [06 条件监测](research-delivery-evidence.md#06-条件监测)。取消固定和取消提醒分别处理。

**小范围方案，建议后置。** 先允许把一条已验证的只读分析固定到个人页，点击才刷新。免去后台预热、布局编辑与跨卡筛选。如果用户只想重复一句提问，[17 收藏](research-skills-quality.md#17-常用问题收藏)已能覆盖该设计目标。是否建设独立看板取决于固定组合的使用频率。

**验收。** 跨月、不同业务时区、源数据迟到、重复打开、某张卡超时、账号切换、调岗和撤权。记录打开看板的实际业务查询次数及最长耗时，验证没有无意创建定时计划或付费模型调用。

## 21 聊天文件分析

> 上传两期 Excel，比较同一批医生哪些人的方案数下降。用户只想在本次聊天使用，不想把文件发布成技能或放入知识库。

**现状。** [发消息](../../web/src/api/agent.ts#L50)只提交文本。[脚本执行器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L87)读取获授权的发布附件，参数编码后限制 16000 字符。持久模式的[只读挂载](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L136)用于本次技能代码。[工作区快照](TASKS.md#t1-64-沙箱工作区原生快照)单份未压缩归档默认 32 MiB，当前生效快照没有按时间自动过期。文件进入工作区后，即使入口附件已删，也可能保留副本。

**产品与组件。** [ChatGPT 文件分析](https://help.openai.com/en/articles/8437071-data-analysis-with-chatgpt)提供表格分析和查看计算过程的体验。项目[镜像定义](../../tools/sandbox-runner/Dockerfile#L15)安装 openpyxl 3.1.5。文档可核实 [只读模式](https://openpyxl.readthedocs.io/en/stable/optimized.html)和 [data_only](https://openpyxl.readthedocs.io/en/stable/tutorial.html) 的含义。未核对部署中的实际镜像或其他分析库，也没有开放任意模型代码执行。

### 本机验证 Excel 最容易出错的三处

使用本机 Python 的 openpyxl 3.1.5，在内存新建两行工作簿。第一行医生编号为文本 `00021`，次数 8。第二行编号为数值 21、格式为 `00000`，次数 4，并隐藏第二行数据。在第一行数据写入公式 `=B2+B3`，不经 Excel 重算直接读回。未写业务文件，未启动项目容器。

| 实际观察 | 直接影响 |
|---|---|
| 只读遍历拿到文本 `00021` 和数值 `21`，后者另有显示格式 | 屏幕上看似相同的医生号有不同存储值。需要权威规则决定能否补零、是否同人，不能擅自合并 |
| 隐藏行仍出现在迭代结果中 | 全部行合计为 12，可见数据行合计为 8。须明确按全表还是可见行统计，无法识别可见范围时说明限制 |
| `data_only=False` 返回公式文本，`data_only=True` 返回空值 | 没有缓存结果时不能当作零。即使有缓存也需区分上次保存的值与本次重算结果 |

### 接入与边界

**统一方案。**

1. 文件通过独立上传入口进入临时对象区，记录不可猜的引用、账号主键、会话、大小、真实类型、校验摘要与保留策略。消息只带引用。取用时核验归属、有效期和本期授权。模型不能直接传宿主路径、对象键或下载凭据。按 [OWASP 上传建议](https://cheatsheetseries.owasp.org/cheatsheets/File_Upload_Cheat_Sheet.html)逐层检查类型和解压上限，结合 [openpyxl 安全说明](https://openpyxl.readthedocs.io/en/stable/)评估 XML 防护。加密、损坏、带宏或格式未支持的文件要明确拒绝或只读处理。
2. 程序先检查表名、表头、重复列、日期格式、缺值、隐藏区、合并单元格、单位与唯一键。给模型最少量的结构和必要样本，表格内容作为数据处理。只有影响结论的歧义才请用户澄清。比较两表时先报匹配、重复、未匹配和不可用行数，行数巨大时流式读取并限制解压量和临时空间。仅抽样时不能声称全表统计。
3. 按业务需要选择授权的固定分析程序或已发布脚本。临时输入单独只读挂载，避免与技能包、启动器和现有工作区混用。只读挂载只能防止改写原件，脚本仍可能复制数据。临时分析默认在无持久快照的独立执行中完成，输出显式选择后另存。不能把整份文件编码进脚本参数、模型提示或长期记忆。
4. 返回来源文件、工作表、列和行范围、清洗规则、排除记录与结果。若需要联查医院数据，继续经网关授权与 H-07 范围过滤。用户上传的医生名单不能证明本人有权查询这些医生。PDF 先限可核对的文字与页码，图片 OCR 保持 H-18 暂缓。
5. 产品须分别说明上传原件、处理副本、聊天中已经出现的结论、导出结果及日志的保留和删除范围。删除或过期后阻止新读，处理中取消后清理临时副本。临时文件不自动进入知识库、个人技能、周期任务或跨会话记忆。需要长期复用时再提供明确的保存入口。保持既有快照表和过期策略不变。

**小范围方案。** 先支持两份列含义明确的 CSV，提供列映射预览、全量汇总和未匹配报告。若真实输入以 Excel 为主，可先支持无宏、单工作表且关键列不依赖公式的 XLSX，增加前述校验。限定一个流程能先验证业务价值，仍需落实账号隔离、临时清理和输出授权。

**验收与待定。** 使用上面的三种样本，补充跨会话复制引用、重复医生号、CSV 编码和分隔符、空表、解压超限、文件中途删除、恶意指令文本、删除后再次执行、工作区残留及数字来源复查。待确定首选文件类型、数据能否发给模型、保留多久以及谁可以保存导出件。

## 第二轮调用核对

核对 `c10dac5` 工作区的源码与现有编译产物。通过标准输入运行 JDK 21 JShell 和 Node，使用合成数据和内存替身。未启动服务或容器，未调用真实账号、数据库、对象存储或模型。以下是方法级观察，未验收网络传输、浏览器实际布局和并发事务。

### 02 同一个截断结果，实时和历史各能看见什么

给 `call_interface` 构造查询月份和指标，工具成功返回一段精简样例 `{"rows":[{"doctor_id":"D1","value":17}],"truncated":true}`，共 57 字节。它只用于测试投影，未调用医生接口。使用 [PlatformToolAdapter.toBlock](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/PlatformToolAdapter.java#L198) 生成真实结果块。按[事件转换字段](../../agent-service/runtime/runtime-agentscope/src/main/java/com/djzy/assistant/runtime/agentscope/AgentscopeEventTranslator.java#L81)构造中立结果事件，并把同一结果块放入历史消息。

| 调用位置 | 观察结果 |
|---|---|
| 工具结果块 | 元数据中 `content` 仍有行和截断标志，`resultSize=57`，状态为 `SUCCESS` |
| [实时投影](../../agent-service/core/src/main/java/com/djzy/assistant/core/sse/SseProjector.java#L64) | 结果事件只含工具名、字符串入参、阶段、`status=success`、`resultSize=57` 和空来源列表。没有行、截断标志或工具调用编号 |
| [历史投影](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L213) | 开始事件带对象形式的入参，结果事件的入参为空字符串。结果同样为 `success` 和 57 字节，没有行、截断标志或工具调用编号 |

所以“查询执行成功”和“已拿到全部数据”要分别表达。上例中截断信息在工具文本中仍可供模型读取，前端工具事件无法据此判断结果完整性。要做互动查询，建议先为实时与历史增加同一份可核验的展示信息及调用关联，避免依靠回答措辞猜测是否有下一页。

### 18 个人看板能复用哪些现有展示能力

把上面实际观察到的实时结果事件、历史开始和结果事件分别交给前端 [newTurn、applyEvent](../../web/src/lib/turn.ts#L123)。实时结果生成的卡片详情含工具名、月份、指标和“结果 57 字节”。历史两条详情分别是工具名及工具名加字节数。历史开始事件的原始参数对象还在卡片 `payload`，但 [compactArgs](../../web/src/lib/turn.ts#L243) 只格式化字符串。这两组工具事件都没有生成业务行数据。

再调用 [renderChatMarkdown](../../web/src/lib/chatMarkdown.ts#L3)，两列表格生成了静态 `table`，内嵌按钮被转义为文字，图片只留下说明。可复用现有聊天页展示文字摘要和静态表格。若用户要固定一个可刷新指标，建议保存授权查询条件，刷新时再校验并调用只读接口。卡片文字和历史调用参数都不足以证明当前仍有权限、结果完整或数据时间有效。此次未实现看板，也未测刷新性能。

### 16 报告能保存什么，第二份会怎样

通过 [ScheduledReports.invoker](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L47) 调用 `save_scheduled_report` 和当前的 `ScheduledTasks`，替换 `ScheduledTaskMapper` 与 `ObjectStorage`，记录每次写对象、登记和删除请求。除连续保存场景外，每次使用独立的空状态。

| 合成输入或状况 | 观察结果 |
|---|---|
| 同一段带首尾空白和末尾换行的 `text`，分别用小写扩展名 `.html`、`.md`、`.txt`、`.csv`、`.json` | 均返回 `OK`，实际交给存储的均为四个字节 `text`。用作 JSON 时内容并不合法 |
| `.TXT`、`.xlsx`、`.pdf` 或纯空白正文 | 均为 `SCHEDULED_INVALID_INPUT`，未请求存储 |
| 1,048,576 和 1,048,577 个 ASCII 字符 | 前者通过，后者拒绝 |
| 349,525 和 349,526 个“数”字 | 前者 1,048,575 字节通过，后者 1,048,578 字节拒绝 |
| 同一期先存 `a.txt` 再存 `b.txt` | 第二次返回 `SCHEDULED_REPORT_EXISTS`，累计只写入一个对象，登记一次，第一份正文未变 |
| 登录名或会话不匹配、执行授权过期 | 前两种返回 `SCHEDULED_OWNER_MISMATCH`，过期返回 `SCHEDULED_RUN_EXPIRED`，均未请求存储 |
| 写对象成功，登记返回 0 行 | 删除本次新对象一次。再次查询若已有报告则报重复，否则报执行失效 |
| 写对象成功，登记抛异常 | 返回工具错误，未请求删除，避免提交结果未知时误删已被引用的文件 |

[保存方法](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L65) 在 UTF-8 计量前会[去掉首尾空白](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledReports.java#L102)。这可能改变首行缩进或末尾换行。若编辑器要保真，另存时应保留原字节、单独判断空白，并按目标格式验证。数据库的[登记和下载条件](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L280)还包括当前领取、空附件位、所属用户和成功状态等限制。登记异常和零行分支由替身注入，真实数据库并发、提交与下载可用性仍需独立验证。

### 21 能否直接沿用技能附件来分析聊天文件

- 在内存替换 HTTP 请求函数，调用 [startTurn](../../web/src/api/agent.ts#L50) 发送 `read data.csv`。捕获到 `POST /v1/agent/sessions/sid-1/turns`，请求体只有 `{"text":"read data.csv"}`，无文件内容或引用。
- 调用 [SkillScriptArchive.inspect](../../common/platform/src/main/java/com/djzy/assistant/common/skill/SkillScriptArchive.java#L41)。单份 CSV 和只装 CSV 的 ZIP 均被拒绝。内存 ZIP 中加入只有注释的 `main.py` 后，脚本和 CSV 都被保留，只有脚本能匹配解释器。含该占位脚本的小文件包总数 200 项可通过，201 项被拒绝。全程没有写出或执行脚本。
- 仅测试 [SkillScriptRunner.run](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java#L87) 的前置入参校验。传 51 个短参数或一个 4,001 字符的参数，都在读取发布附件前返回 `SCRIPT_ARGUMENTS_INVALID`。

技能包检查可以复用其中对解压量、数量和路径的限制思路。用户的临时数据仍需要独立上传、授权和清理，避免把一份个人数据打包进可发布、可执行的技能。
