# 数据助手产品改造调研总览

[返回候选清单](product-improvement-proposals.md) · [统计分析原始讨论](data-analysis-design.md) · [主线任务](TASKS.md) · [工具结果大小与续读专项](research-tool-output-limits.md)

范围覆盖 01 至 23 和 H-07。代码基线为 `c10dac5`，另含本地已有的两份讨论稿。这里记录可取舍的研究结论。确认开发范围后再调整主线，原有暂缓事项继续遵循原决定。

## 阅读方法

准备选方案时可看[逐项讨论稿](product-decision-options.md)，覆盖原有 24 项和后来单列的接口参数反馈。除完整与小范围做法外，按[六类用户问题](product-decision-options.md#哪些问题适合放在一起决定)比较不同入口、执行方式和数据去向。另有[八名医生补报试验](product-decision-options.md#一次小样本核对)，用来核对统计对象和可比分母。

- **现有能力**以链接到的仓库实现为准。注明本地核对的地方只代表对应样本及环境。
- **产品参照**用于说明其他产品解决了什么问题。能否接入本项目，按实际框架版本、数据权限和业务约束另行判断。
- **建议和验收**描述可选的实现路径与验证办法。按主题给出统一方案与小范围做法，便于逐项决定投入。未经验证的性能、适配范围和业务规则不计入已交付能力。

## 工具返回结果大小专项

[问题清单、定位顺序与改造取舍](research-tool-output-limits.md)区分了来源已缺、传输解析失败、转存和模型只见预览、日志无法继续四类情况。原有 25 个议题编号不变。

- 接口与知识库见[医生第 5,001 行、网关与 JSON](research-interface-output-boundaries.md)及[检索原文和证据补充](research-knowledge-output-boundaries.md)。
- 沙箱见[原生执行器的 88 组字节边界](research-script-output-boundaries.md)。原生转存、分段读取及新建运行时继续聊天见[会话日志与大结果](research-runtime-output-boundaries.md)。

## 第十轮反例与取舍

[本轮 25 项证据与建议顺序](research-counterexamples.md)按原编号整理。先看[删除计划后能否再次排队](research-report-recheck.md#删除计划后过期的一期还能回到队列吗07)和[回查原话时列表位置改变](research-history-replay.md#定位原话与中途撤回)。[方案选择表](product-decision-options.md)保留两轮的逐项链接。

- 医生分析见[全院净变化与跨科](research-amount-bridge.md)、[十万人中的前十和并列](research-ranking-pages.md)、[月末、补跑和参数反馈](research-calendar-contract.md)。文件分析见[读齐所有行仍会漏人](research-spreadsheet-values.md)。
- 现有聊天与计划见[原话、历史分支和建议](research-history-replay.md)与[监测、报告和跳转](research-report-recheck.md)。授权与选模型见[发布预览、技能详情和上下文](research-grant-recheck.md)。
- 知识库见[Markdown 中的条款与代码示例](research-markdown-locations.md)。需要核对改版时一并查看前轮的 XMind 节点定位。

## 第九轮逐项核对

[全部 25 项的新证据和取舍](research-decisions.md)标明哪些是项目方法实测，哪些是组件行为、候选查询和模拟判断。原有[方案选择表](product-decision-options.md)可以逐行进入本轮证据。

- 医生分析先看[同一份数值对应不同的医生](research-comparison-identity.md)与[总量、出诊日均和查看范围](research-comparison-periods.md)。文件导入另见[五名医生为何只读出两名](research-sheet-reading.md)。
- 记忆、项目、分支、收藏与建议见[回到原对话和继续提问](research-conversation-actions.md)。知识库见[四个节点同名同文如何定位](research-node-locations.md)。
- 计划监测、定时交付、历史弹窗、报告编辑、看板与业务跳转见[从查两个月到打开原报告](research-delivery-views.md)。角色、发布、团队复用和模型选择见[运行时实际采用哪一份配置](research-authorization-decisions.md)。

## 第八轮改法对照

[四个问题与建议顺序](research-methods.md)对照不同选择能解决什么、代价有多大。知识库先看[PageIndex 实际读到的页](research-page-evidence.md)和[LightRAG 重建后的片段定位](research-relation-evidence.md)。医生分析看[精确编码、翻页和定义取数](research-option-solutions.md)及[十万人样本的名单更正](research-report-delta.md)。调度分开看[跨用户排队与聊天忙碌](research-schedule-fairness.md)和[给手动提问预留额度](research-chat-reserve.md)。本轮沿用原议题和立项状态。

## 第七轮重点核对

[四个方向的选择与建议](research-followup.md)追踪一条回答在补报、切换版本或翻页之后是否仍有可核对的依据。分项见[检索事务与授权](research-source-transactions.md)、[两种组件的原文覆盖](research-source-batches.md)、[两期医生名单更正](research-doctor-revisions.md)、[指标选项分页与口径](research-option-pages.md)及[定时补跑的日期与排队](research-schedule-time.md)。保留现有立项状态。

## 第六轮场景核对

[七个场景和 25 项进度](research-workflows.md)区分项目实调、合成模拟与关联建议。优先看[检索时版本切换](research-citation-versions.md)和[数字校验的适用范围](research-number-checks.md)。医生分析另有[统计对象、分母与排名](research-rate-comparison.md)、[嵌套参数和动态选项](research-analysis-contracts.md)。后续复用见[条件监测与补报](research-monitoring-decisions.md)、[分享技能和私人内容](research-skill-portability.md)、[聊天比较两份大表](research-file-comparison.md)。本轮只调研，未变更既有决定。

## 第五轮设计核对

[哪些问题能沿用现有机制](research-design-checks.md)进一步核对四组选择。包括[聊天重连和历史回放](research-message-boundary.md)、[金额保真、行数上限及转存失败](research-result-fidelity.md)、[编辑与调度并发](research-plan-edits.md)、[已读技能后的权限变更](research-access-changes.md)。这些试验用于缩小改造范围，仍需按场景选择方案。

## 第四轮方案对照

[六类问题、25 项选择和建议顺序](research-choice-trials.md)说明哪些观察会改变选型。按场景查看[指标、参数与精度](research-query-options.md)、[计划修改与固定报告](research-report-options.md)、[拆分授权和审计](research-access-options.md)、[原话回查与复用](research-reference-options.md)、[原件切换与跨表核对](research-source-options.md)、[模型请求和展示](research-model-options.md)。各项区分现有行为、隔离试验和待讨论方案。

## 第三轮验证

[八项核对与建议顺序](research-validation.md)从“问有多少人、看名单、导出同一批人、改成每周交付”串起本轮结论。包括[跨业务 MyBatis 模板及字典移植](research-query-engine.md)、[百万与千万行查询及翻页变化](research-database-trials.md)、[撤权后的旧副本](research-revocation.md)、[模型续读与压缩](research-analysis-context.md)及[定时报告回执丢失](research-scheduled-recovery.md)。继续按原 24 个议题讨论，未新增开发任务。

## 第二轮调用记录

这次从“程序实际交给模型什么、实际要求下游做什么”继续核对。下表按发现定位到证据。保持原 24 个议题的编号与决策状态。当前功能、尚未实现的设计和隔离试验的区别见各节。

| 重点 | 观察 | 对原方案的影响 |
|---|---|---|
| [从查指标到取数](research-call-chain.md) | 一次详情工具可拿到契约和候选，随后查值。技术上可直接提交已知参数，执行仍重新授权 | 保留现在的两个工具。候选取不到、候选为空和业务无数据分开处理 |
| [缺参和错误提示](research-call-chain.md#参数填错为何会提示工具故障) | 缺指标或填错月份都提示“工具暂不可用”。多传 `group_by` 和撤权时收到同一句提示 | **优先修正可确定的业务参数错误**，让模型有机会改正。身份和权限不明仍拒绝 |
| [数字精度](research-call-chain.md#金额在哪一步发生了变化) | 医生服务与网关的金额一致，Agent 转换响应时部分大额小数发生分位变化 | **先保住原值，再做数字校验**。对照试验中按十进制读取保留了 8 组原值 |
| [两期多表统计](research-analysis.md#第二轮调用核对) | 同一张方案的多条药品行会放大数量和金额。忽略后期权限和同步状态，样本中未开方人数从 2 变 4 | 在固定 SQL 内先控制业务粒度，并核对两期是否可比。分析框架只复用明确的计算规则 |
| [表格、报告与聊天文件](research-results-files.md#第二轮调用核对) | 工具正文中的截断标志没有传到网页工具事件。内容为 `text` 的文件能按 `.json` 保存。只放 CSV 的技能包会被拒绝 | 实时和历史使用一致的完整性说明。保存和交付时校验约定格式。临时上传应与已发布脚本分开 |
| [任务交付、原文与资料变化](research-delivery-evidence.md#第二轮调用核对) | 无附件的文字答复可走到请求判成功的步骤。多页来源合并，给地址拼页码还会被过滤。XMind 同路径换附件内容时节点树也可能不变 | 在 07 核对真实附件，09 分离页码与原件链接，10 限定文字对比能证明的范围 |
| [有效授权](research-permissions-workspace.md#第二轮调用核对) | 46 次控制器调用中 17 次到达模拟下游，29 次拒绝且无转发。一个技能新增绑定后，3 人多了技能路径，其中 1 人首次可直调 | 12 分开计算两种资格，按账号去重。19 共享步骤不能顺带授予团队接口 |
| [经验复用与质量](research-skills-quality.md#第二轮调用核对) | 技能保存会核对声明依赖，未验证示例文本里的指标。模拟把新建议类别填在偏好范围中会走错采纳动作 | 组织核验需独立业务题。新增计划建议先让用户审阅草稿，保持主动提交 |
| [历史、模型与业务页面](research-permissions-workspace.md#1415-回查定位能否直接用于项目隔离和聊天分支) | 从选中消息开始回查可包含下一轮。增加模拟用途字段没有改变生效模型，页面参数也没有替换登录身份 | 分支要限定读到哪里。模型用途和身份都需要程序核实，不能依赖调用者自填参数 |

**建议的讨论顺序。** 除原来优先的 07、12 外，优先决定两项已可复现的问题，分别是业务参数反馈和十进制保真。两项可以独立改进，不需要等通用分析平台完成。之后以逐医生比较串起范围、计算、展示和证据。

**如何解读结果。** 现有医生查询走本机回环 HTTP、Spring 和内存 MyBatis，工具参数由试验程序给定。逐医生方案比较走独立合成数据和候选查询。授权、会话、报告等组件在注明的位置用内存对象替代外部依赖。当前尚未开发的产品能力只核实了可复用部件和限制。三类证据不能合并解读为 24 项功能已经实现或上线验收通过。

## 专题索引

| 专题 | 涉及议题 | 建议先看 |
|---|---|---|
| [统计分析、数字校验与业务范围](research-analysis.md) | 01、03、H-07 | 191 万行对比、固定 SQL 复用、数字误判、真实业务隔离 |
| [交互结果、报告、看板与文件](research-results-files.md) | 02、16、18、21 | 结果如何下钻和复查，Excel 数据怎样避免误算 |
| [个人经验、纠错与评测](research-skills-quality.md) | 04、05、13、17、19、23 | 哪些内容能复用，分享给别人后是否增权 |
| [任务交付与知识证据](research-delivery-evidence.md) | 06、07、08、09、10 | 计划算不算成功、原文在哪里、版本变更如何核实 |
| [授权、项目与业务系统](research-permissions-workspace.md) | 11、12、14、15、20、22 | 防止权限变化被忽略，约束聊天、模型和外部页面的访问范围 |

## 哪些值得先讨论

1. **交付和权限。** 07 要 HTML 却只收到文字，正常结束与故障恢复都应核实该期实际附件。12 给已发布技能加接口时，管理员需要知道谁新增了调用资格，尤其是写接口。这两项可独立做，已用模拟输入核对过关键步骤，未据此认定某次用户操作已经受影响。
2. **数据分析建议先跑通一个问题。** 用“前期开过、后期没开的医生有多少，分别是谁”串起 H-07、01、03、02。业务服务先按身份确定两期可比范围，使用固定 SQL 计算完整集合，核对数值和名单后才允许下钻。对照科室月汇总再决定公共计算放在哪一层。真实业务接入前必须明确权威关系和最老数据库版本。
3. **让结果更容易找回和核对。** 08 先从现有执行记录找回已结束的一次性任务。09 先让同一 PDF 的两个出处能分别打开。11 先帮助本人分清未获授权、接口停用和服务暂时不可用。这三项不依赖完整分析平台。
4. **减少重复操作时保留用户选择。** 先验证个人问法、技能、常用查询和组织标准方案各自解决的实际问题。再评估看板、共享、模型分流和主动建议。用户是否常用、节约多少时间、模型选对率和实际成本仍需样本。

## 全部议题逐项结论

点击编号进入该项的源码依据、外部参照、两种接入方式和验收建议。下表中的建议均待决定，H-07 沿用已确定的要求。

| 议题 | 调研结论 | 建议先做的最小验证 |
|---|---|---|
| [01 统计分析](research-analysis.md#01-怎样复用固定主查询做跨期分析) | 固定业务 SQL 可复用，嵌套层数由实际统计问题和目标库决定 | 同一条件查人数与全部分页名单，对照有权限的真实样本 |
| [02 交互结果](research-results-files.md#02-交互式查询结果) | 实时与历史都需要可重新核权的结果引用 | 科室表格下钻到医生，核对时间、合计、翻页和撤权 |
| [03 数字校验](research-analysis.md#03-数字校验) | 组件能复算算式，仍可能漏掉文本正负号和指标错配。部分精确金额在进入模型前已变化 | 先保留精确值，再核实两期值、方向和单位，展示可复算公式 |
| [04 常用分析](research-skills-quality.md#04-常用分析与组织标准方案) | 个人条件和组织核验过的流程各有用途 | 在技能草稿加一条可核对的业务示例，换月再跑 |
| [05 回答纠错](research-skills-quality.md#05-回答纠错与人工复核) | 纠正本轮、长期偏好、提交复核需要分开 | 先提供纠正和诊断编号，写入不自动重放 |
| [06 条件监测](research-delivery-evidence.md#06-条件监测) | 只读检查须放在后台身份已生效、模型调用之前 | 一个指标一个阈值，验证未触发、缺数、迟到及重复提醒 |
| [07 定时交付](research-delivery-evidence.md#07-定时任务交付检查) | 未尝试保存文件的正常回复有机会被判成功 | 两个结束入口共用本期附件检查，先测指定 HTML |
| [08 个人工作中心](research-delivery-evidence.md#08-个人工作中心) | 一次性计划删除后仍有本人执行记录可查 | 在计划页加跨计划的全部执行列表和原聊天跳转 |
| [09 原文定位](research-delivery-evidence.md#09-原文定位) | 自动来源卡按文件合并会丢失多个位置 | 同一 PDF 两页分别定位，再扩展到逐句引用 |
| [10 资料变化](research-delivery-evidence.md#10-资料变化与多模态理解) | 旧索引可能已清理，需核对两份仍有权读取的原件 | 先对照文字条款和出处。图片与附件识别继续暂缓 |
| [11 权限诊断](research-permissions-workspace.md#11-权限诊断) | 可见、可调用、指定技能可用和可看哪些数据各有判断 | 本人自检，核对实时与定时差别和服务故障 |
| [12 技能发布影响](research-permissions-workspace.md#12-技能发布影响) | 新增直调资格与新增技能调用路径的人数可能不同 | 预览先标读写与确认，再用已有直授权和无直授权两人核对 |
| [13 业务评测](research-skills-quality.md#13-业务评测) | 能连上模型无法证明会选对工具和证据 | 先固定工具结果测程序，必要时再按预算运行脱敏题 |
| [14 项目空间](research-permissions-workspace.md#14-项目空间) | 聊天归类后，个人记忆仍可能跨项目召回 | 先做个人分类，是否需要严格隔离另行决定 |
| [15 聊天分支](research-permissions-workspace.md#15-聊天分支) | 当前核对的原生日志入口可回读，未发现直接新建独立分支的方法 | 先引用一轮开新对话，不继承写入、确认和执行状态 |
| [16 报告编辑](research-results-files.md#16-报告编辑器) | 原交付件需保留，编辑稿须区分人工数字和查询事实 | 只改一段并另存副本，校验并发编辑和导出 |
| [17 问题收藏](research-skills-quality.md#17-常用问题收藏) | 重复问一句话可复用聊天输入框 | 先支持再次编辑，用户主动发送 |
| [18 个人看板](research-results-files.md#18-个人看板) | 主动查看和定时提醒可以独立使用 | 固定一条只读分析，手动刷新并显示数据截至时间 |
| [19 团队共享](research-skills-quality.md#19-团队技能共享) | 把分享步骤直接做成给角色发布绑定接口的技能，可能额外授予资格 | 作者先审阅脱敏步骤，接收人按自己的权限使用 |
| [20 按任务选模型](research-permissions-workspace.md#20-按任务选择模型) | 需同时覆盖聊天、记忆、草稿和知识库。先限定数据去向 | 用脱敏题比较一种后台用途，确认收益后再决定分流 |
| [21 聊天文件](research-results-files.md#21-聊天文件分析) | 临时输入需与工作区快照分开，Excel 隐藏行、编号和公式会影响结果 | 两张表比对，明确有效行、匹配规则、临时数据清理 |
| [22 业务系统嵌入](research-permissions-workspace.md#22-业务系统嵌入) | 页面传来的科室只是筛选建议，不能证明有权限 | 先独立打开并登录，核对账号切换与参数篡改 |
| [23 主动建议](research-skills-quality.md#23-主动工作建议) | 直接扩展当前建议类型可能误存为偏好，自动发送还可能直接建计划 | 仅预填任务草稿，用户主动提交后才创建 |
| [H-07 业务数据范围](research-analysis.md#h-07-业务数据范围) | 业务服务用可信身份和权威关系过滤，无法核定时拒绝并审计 | 首个真实业务域覆盖统计、明细、导出、刷新、后台和旧结果复用 |

## 首轮验证范围

| 方法 | 证据和边界 |
|---|---|
| 仓库源码与产品资料 | 按主题列出代码、官方资料、建议和待确认点。成熟产品的做法是参照，未采购或部署外部分析产品 |
| [MyBatis 3.5.17 和 H2](research-analysis.md#mybatis-复用试验) | 同一配置可在加载期跨 XML 引用固定片段。项目当前按仓储加载，正式接入仍需核对装配 |
| [SQLite 内存对照](research-analysis.md#四种写法的对照试验) | 191 万条合成数据，4 种写法各计数 4 次，都得到 2 万人。[逐人复核](research-analysis.md#逐医生核对与下降口径)名单一致。另测仍开方但下降与下降超过一半。未证明真实旧库性能 |
| [数字组件](research-analysis.md#本机复现) | 核实异号、同数不同指标、年份忽略及“人次”不识别。未对聊天服务做端到端验证 |
| [Excel 读取](research-results-files.md#本机验证-excel-最容易出错的三处) | 用 openpyxl 3.1.5 读内存样本，观察编号类型、隐藏行和无公式缓存。未运行部署镜像 |
| [AgentScope Java 2.1.0-beta2](research-permissions-workspace.md#15-聊天分支) | 检查三个原生日志入口的公开方法，未验证分支写入或重放 |

第二轮的验证范围与结果见[调用记录](#第二轮调用记录)。两轮均没有修改业务代码或项目数据库，没有调用付费模型。真实医院数据、最老业务库、真实模型效果、负载及用户体验需在对应范围获确认后另行验收。
