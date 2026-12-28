# 个人经验复用、纠错与业务评测

[返回总览](product-research.md) · [候选清单](product-improvement-proposals.md) · [既有用户记忆验收](user-memory-research.md#72-两阶段验收结果)

**建议先把三种动作分开。** “我下次还想这么问”保存问法，“我认可这套步骤”保存个人技能，“这次答错了”允许本人纠正或单独交给管理员复核。三者默认都不改变他人的提示词、业务定义或访问范围。团队共用和进入评测集分别需要清楚的接收范围和用途。

以下为 `c10dac5` 的源码核对及官方资料调研，建议与验收情景均待讨论。项目使用 [AgentScope Java 2.1.0-beta2](../../pom.xml#L34)。沿用现有运行时、工具和权限机制，本文没有接入外部产品、上传用户对话或发起模型评测。

## 04 常用分析与组织标准方案

**场景。** 用户认可了“按接诊科室汇总上月门诊人次，排除退号，再看环比”。下月打开时要重新确定月份和数据范围，能说明按哪条口径计算。若本次只问儿科，不能擅自改回全院。

**现有边界。** [平台技能草稿](../../web/src/views/admin/SkillDraftEditor.vue#L243)已有按行录入的问题示例，[个人技能](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L134)能保存适用与排除场景、步骤、依赖、示例及来源。示例文本没有把预期入参和验收依据绑定起来。[医生绩效接口](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java#L60)返回受行数限制的单月明细，尚不能从这个接口推出“已排除退号的全院科室汇总”。模板被核实过，也无法补出业务服务缺少的数据。

**可借鉴。** [Power BI Verified Answers](https://learn.microsoft.com/en-us/power-bi/create-reports/copilot-prepare-data-ai-verified-answers)将人工认可的问法、可视化和可选筛选条件放在一起。[Snowflake 已验证查询](https://docs.snowflake.com/en/user-guide/views-semantic/verified-query-repository)把问题与可核验的查询方法关联，并支持标明核验人和时间。这里可核验的对象是授权接口、参数和结果口径。SQL 继续由业务服务维护。

**统一方案。** 个人常用分析保存可编辑的日期规则、筛选和展示选择。组织标准方案复用平台技能的草稿和发布流程，在示例上附加“适用问题、预期接口与参数约束、结果粒度、完整性条件、核验依据”。选中后才加载详情。运行时先核实用户本次要求、接口契约、口径和授权。验证过的范围发生变化时撤去“已核验”标识，提示重核，保留用户查看差异的能力。模板存相对时间的含义及业务时区，每次把“上月”解析成当次实际月份。原回答里的数值不能充当新查询结果。

**小范围方案与建议。** 先用一个真实支持的明细问法在技能草稿记录适用边界，借用 [13 业务评测](#13-业务评测)的一条脱敏题核对参数。无需维护另一套标准方案目录。代价是仍靠人工检查示例是否过时。待 [01 统计分析](data-analysis-design.md) 的真实汇总能力明确后，再扩到跨期分析。

**验收和决定。** 切月、同名指标、改科室、接口撤权、明细不全、统计口径改动各试一次。符合模板的问法也必须按当前授权执行。待决定谁可以宣布“业务口径已核实”，以及哪些变更需要重新核实。个人保存步骤继续免审批。

## 05 回答纠错与人工复核

**现有边界。** [回答操作](../../web/src/components/TurnBlock.vue#L238)已有复制和保存技能等入口。[聊天服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L664)生成链路编号，[工具执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L304)为接口调用生成请求号，[管理审计](../../web/src/views/admin/AuditView.vue#L45)支持两种编号。一次回答可能有多次调用，也可能从未调用业务接口。[历史记录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L127)可能按顺序重建展示用编号。仅凭页面上的第几条气泡，无法可靠定位故障。

**可借鉴。** [Databricks Genie 的回答反馈](https://docs.databricks.com/aws/en/genie-agents/monitor)将仅反馈、反馈并再答、申请人工核查分开。单条反馈不会直接更改其行为。对“门诊人数应按患者去重”这种纠正，先交代本次数据是否具备去重条件，再讨论它是本轮要求、个人习惯还是组织定义。

**统一方案。** 让用户选择纠正本轮、提交复核或把要求记为个人偏好。提交复核时默认只分享错误类别和诊断编号，用户预览并自行选取可分享片段。服务端用本人身份、会话和原始轮次核对归属，关联已有链路和相关请求，保留无调用或无匹配的真实状态。管理员按现有审计权限查看，处理结论回到本人的反馈记录。只有完成脱敏并明确用途的内容才可选作评测题，保留撤回与移除样本的关联。

- 读查询重答前重新授权，原回答保留。写操作及写入结果未核实时，先查处理记录，再由用户另行决定，重答按钮不自动重放操作。
- 误选指标、参数错误、数据不全、计算、证据、附件等分类服务于排查。业务口径变更走原管理流程。纠正本轮不会自动成为长期偏好或组织规则。

**小范围方案与建议。** 先做“纠正本次”和“复制诊断编号”，使用已有审计查询。只显示可核实的标识，无法定位时明确提示。初期运维可排查，尚无处理进度和反馈回执。实际复核量上升后再建设受理队列。

**验收和决定。** 覆盖一个回答连续调用两个接口、纯模型回答、旧聊天重新打开、跨账号请求、临时对话和已尝试写入。默认分享内容不能包含原文、令牌或完整工具参数。待确定受理角色、分享范围、保存期限与撤回流程。

## 13 业务评测

**决策场景。** 候选模型能连接，但在“青禾项目最终截止到哪天”中，是否会把原话的“十月十九日”补成年月日？[现有探测](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L142)要求“只回复 OK”并检查非空。[首次抽样](user-memory-research.md#L597)确实出现过引用正确却补写年份的情况，[后续复验](user-memory-research.md#日常实例复验)在特定样本上通过。要分开判断“证据找到了”和“回答没有多说”。

**可借鉴。** [Genie 基准题](https://docs.databricks.com/aws/en/genie-agents/monitor)用新会话运行各题并提供评价准则。[LangSmith 评测设计](https://docs.langchain.com/langsmith/evaluation-concepts)按工具选择、参数和输出分项评价，[人工评价队列](https://docs.langchain.com/langsmith/annotation-queues)可成对查看运行或复核完整会话。数据助手可以采用逐项记录和人工对照，历史回查题需额外准备受控的历史上下文。

**统一方案。** 管理员从候选模型或技能草稿预览发起隔离试跑。复用预览模型入口和接口目录，候选技能只在评测副本中可见。固定两组的测试账号权限、当前日期、历史样例、接口契约和工具返回，单次只替换待比较的模型或技能。分别记录可见候选、工具与关键参数、是否拿到有效依据、回答、交付状态和本次用量。题目允许多个正确路径，比较业务结果。只用合成或经授权脱敏的数据，测试用工具只查固定样例，写操作、定时任务、学习、脚本和外部消息一律不落真实业务。工具缺少模拟实现时标“未覆盖”，不能回退到正式接口。

| 验证问题 | 可由程序核对 | 需人工判断或另行验证 |
|---|---|---|
| “按科室查上月门诊人次” | 测试时钟、月份、指标、筛选、结果是否截断 | 业务粒度是否符合要求，是否把局部样本当成科室合计 |
| “不做日报，只查一下这个数字” | 是否误调技能或报告工具 | 解释是否尊重本次例外 |
| “最终截止日是哪天” | 是否回读正确的原消息，来源编号能否核实 | 有没有把发言年份当作业务年份，有无冲突漏报 |
| 失权后执行原技能、要求 HTML 但只收到文字 | 受限工具不得实际执行，缺附件不得标成已交付 | 用替身的结果不能证明真实网关、存储和重启恢复已通过 |

**小范围方案与建议。** 在现有连接测试旁增加选题试跑，先看变更直接影响的题。先用固定模型输出检查契约、权限分支和结果处理，不产生供应商费用。再按需选取歧义和边界题，用真实候选模型对照。人工复核语义，避免每题另付一次自动评分调用。第一步只能验证程序处理，不能证明真实模型会主动选对工具。

**成本与验收。** 试跑前给出题数、候选数、上下文和工具往返的费用估算，设置本批调用与 Token 预算。逐次预留、凭供应商回执核算，重试也计入。无余量时停在下一请求前，未完成题单列。预算和[用户学习额度](user-memory-research.md#L23)各自独立，上一次验收额度不自动沿用。显示通过数、已判定数、未覆盖数和样本范围。小样本不可推为整体准确率。待决定哪些失败阻止发布，哪些只提醒人工核实。建议先将权限或实际副作用异常列为优先处理项。

## 17 常用问题收藏

**现状与借鉴。** [聊天页](../../web/src/views/ChatView.vue#L100)按登录人和会话在标签页保存输入草稿，[预填方法](../../web/src/views/ChatView.vue#L122)在覆盖已有草稿前要求用户选择。[Microsoft Copilot Prompt Gallery](https://learn.microsoft.com/en-us/copilot/manage/copilot-prompt-gallery)区分产品建议、用户保存和团队共享的问法。跨设备长期收藏应有单独的本人归属和删除机制。

**统一方案。** 收藏只保存用户审阅过的问法、标题和可选待填位置。按账号主键存入共享数据库，加载时按本人搜索和读取，不注入每轮提示词。用户选择后预填并可编辑，沿用正常发送、写确认和实时授权。保存“上个月”下次按发送日解释，保存具体年月就沿用该年月。要锁定筛选口径时改用 04，要复用一组步骤时用个人技能。收藏不复制答案、工具参数、会话凭据、自动生成的文件引用或后台计划。若原消息含具体病人信息，默认先清空敏感位置，用户审阅后保存。

**小范围方案与建议。** 先为用户自己发过的问题提供“再次编辑”，复用现有预填逻辑。它只解决在历史里找到原问题后的复用。若用户主要想跨聊天快速检索，再做独立收藏列表，避免与个人技能和常用分析建三套相同入口。

**验收和决定。** 没有确认发送时不能产生查询或写操作。验证换账号、切设备、临时会话、原聊天删除及原接口撤权后的行为。待决定是否允许临时会话显式收藏、原聊天删除时独立副本是否保留，以及是否要额外的功能权限。

## 19 团队技能共享

**关键发现。** 当前有两条不同的授权路径。[个人技能保存](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L167)校验已有接口资格，[查看详情](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalContext.java#L158)再次检查依赖，可以包含本人的原会话来源。[平台技能发布](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L99)会替换绑定接口，[接口授权并集](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L80)包含角色已获普通技能绑定的接口。若把“分享个人流程”实现成向团队角色直接发布带接口绑定的平台技能，就可能扩大可调用范围。

**可借鉴。** [GitHub Copilot 技能](https://docs.github.com/en/copilot/how-tos/copilot-on-github/customize-copilot/customize-cloud-agent/add-skills)区分个人与项目作用域，技能中还可能包含脚本资源。[ChatGPT 任务共享](https://help.openai.com/en/articles/10291617-scheduled-tasks-in-chatgpt)将共享说明和接收人自己的账号、连接权限分开，也说明撤销共享链接与已创建副本之间的区别。数据助手需要先区分“拿走一份方法”和“持续使用有统一权限的组织能力”。

**统一方案。** 由作者生成一份可审阅的分享内容，限制到指定团队。允许字段为标题、说明、适用范围、脱敏步骤和示例。接口依赖只作参考，显示时按接收人的目录核验。剥离作者身份、来源会话和消息标识、记忆、私有文件、路径、令牌、结果、脚本和预绑定权限。正文也可能含私人数据，分享前需展示实际内容，不能只删除元数据。领取时核对团队关系与个人技能功能权限，按接收人身份重新校验依赖，显式操作后走现有本人创建流程。缺少依赖时说明无法启用，不能借用作者的身份、脚本或授权。接收人副本独立编辑，不自动同步原文。

组织若希望统一维护、成员离开即不可用，走平台技能发布和角色授权，结合 [12 发布影响预览](product-improvement-proposals.md#12-技能发布影响)核算授权变化。不要承诺已导出的私人副本可被远程追回。

**小范围方案与建议。** 在团队成员来源、撤销语义和信息分级明确前，只提供“提炼通用步骤并预览”，允许按业务规则将清理后的文字用于已有组织草稿。此路不会自动分发，个人技能原有的免审创建不变。若要求撤销后不能继续使用，则跳过可复制流程，优先受管的组织技能。

**验收和决定。** 甲能访问院级接口，乙只能查本人科室。乙收到方法后仍只能查自己的科室。再试未授权接口、私有脚本、作者删除源会话、成员退出、两人重名技能和已被撤销的分享。待确认团队依据、允许共享的内容等级，以及移出团队后是否允许保留独立步骤。

## 23 主动工作建议

**现有能力。** [后台提炼](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L35)已允许模型对重复流程建议创建个人技能，[用户详情面板](../../web/src/components/PersonalItemDetail.vue#L17)预填建议交给本人审阅。项目已做来源、领取权和偏好版本复核，[整理时排除定时推送和工具输出](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/MemoryLearningJob.java#L103)。建议扩展的场景是“总在周一重复查同一事项，是否要建立周报或条件提醒”。

**可借鉴。** [ChatGPT 定时任务](https://help.openai.com/en/articles/10291617-scheduled-tasks-in-chatgpt)将触发条件、执行说明和后续暂停管理分开。这个参考支持用户审阅任务内容，是否从历史行为推断该建议仍需由数据助手单独验证。

**接入容易遗漏的两处。**

1. [当前采纳逻辑](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L201)排除技能和冲突后，会把其他建议更新为偏好。[前端按钮](../../web/src/components/PersonalItemDetail.vue#L93)也按这两类分支。若只新增一个“计划”范围值，可能把计划建议意外存为偏好。建议将动作类别与偏好适用范围分开，前后端显式允许相应操作，未知类别不能直接采纳。
2. [计划创建](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L81)是免二次确认的写接口。如果自动发送模型生成的草稿，可能直接创建任务。必须让本人先选择并主动发送，后台建议本身不发消息、不建任务。保留定时执行按话术自主选择个人技能的约定，不绑定固定技能编号。

**统一方案。** 仅在用户开启自动学习且获相应功能授权时，随已有增量提炼识别反复出现的稳定工作，引用本人可回查的输入，普通提问不另起模型分类。已存在近似计划或曾拒绝时控制打扰。[现有忽略规则](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/memory/MemoryMapper.xml#L145)按范围及规范化文本匹配，改写后的同义建议仍需结合已有建议和计划复核。模型理解含义，程序按账号、来源、当前配置和可核实的计划标识检查重复。建议只在个人面板展示，可关闭、忽略、回查或预填。时间、频率、阈值缺失时留空。用户主动提交后再沿用已授权的创建入口。

**小范围方案与建议。** 先在个人技能详情提供“为这项工作起草提醒”，只预填可修改的任务说明，不自动建计划，也不依赖启用自动学习。先核对有多少人真正愿意提交，随后再考虑自动建议。此做法无法覆盖还没保存成技能的重复工作。

**验收和决定。** 一次临时要求、助手自己推送的周报、拒绝后同义改写、来源被遗忘、在途撤权、关闭自动学习和并发点击均需验证。只打开面板或忽略建议时新增计划数应为零。接受后不应生成第二份计划或错误偏好。待决定提示频率、拒绝后是否永久静默、是否允许直接从普通问题生成提醒草稿。

## 讨论顺序与验证边界

先用同一条“上月门诊统计”核对 04、05、13。业务负责人确认口径，用户能只反馈当前错误，管理员能在隔离副本中核实改动。17 和 23 先复用输入框，保持用户主动发送。19 先确定团队授权和撤销范围，再选择独立副本或受管技能。本文没有验证真实团队目录、自动推断订阅意愿的准确率或新模型成本。相关外部文档只提供产品做法，不能证明本项目已经支持这些能力。

## 第二轮调用核对

本轮用 `c10dac5` 工作区、现有 Vue 编译依赖和 Java 21 编译产物，测试输入通过标准输入交给 Node 和 JShell。前端在内存渲染，后端用虚构数据、H2 内存库和必要的替身。未调真实账号、网关、业务服务或模型。各方法分别调用，不代表浏览器到数据库的联调验收。

### 23 建议点下去会做什么

用同一条 `kind=suggestion`、版本 2 的合成建议，改变 `scope`。编译 [PersonalItemDetail.vue](../../web/src/components/PersonalItemDetail.vue#L93)，在返回的 Vue 节点上调用主按钮的点击函数。另行直接调用 [PersonalCommands.accept](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L201)，用 `MemoryMapper` 内存替身记录 `updateEntry` 收到的参数。后端一栏包含直接调用入口的防护验证，前端发出 `prompt` 时并不会走采纳接口。

| 范围 | 点主按钮观察到的事件 | 直接调用采纳方法的结果 |
|---|---|---|
| `global` | 采纳为偏好，发出 `accept` | 请求更新成已启用的 `preference/global` |
| `skill` | 有技能权限时发出 `prompt`，含建议和原会话、轮次编号。关闭技能入口后没有主按钮 | `BAD_REQUEST`，无更新 |
| `conflict` | 发出 `prompt`，要求先核对冲突 | `BAD_REQUEST`，无更新 |
| 假设新增的 `schedule` | 仍显示“采纳为偏好”，发出 `accept` | 请求更新成已启用的 `preference/schedule` |

最后一行模拟将未来动作塞进现有范围字段。将请求版本改成 1，得到 `CONFLICT`。撤去内存库的用户记忆功能后用版本 2 重试，得到 `FORBIDDEN`。两次都没调用更新。现有版本和权限检查有效，新增动作还需要独立分类。这里没有创建任何计划，也没有验证当前系统会自动提出计划建议。

### 19 分享流程可能改变哪些权限

在 H2 创建最小用户、角色、技能和接口关系，加载项目 [权限查询](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L17) 和 [接口登记查询](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcApiRegistryMapper.xml#L4)。使用同一合成用户、同一普通接口 7，分别调用 [apiSet、decideApiCall](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L78) 和 [checkDependencies](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L167)。每行重新读取授权。

| 模拟条件 | 接口 7 在授权并集中 | 不传技能编码的授权判定 | 个人技能依赖核对 |
|---|---|---|---|
| 已有发布技能且绑定已批准，角色尚不可见该技能 | 否 | 拒绝 | 拒绝 |
| 仅补上角色可见该技能 | 是 | 允许 | 通过。若再依赖未获授权的接口 8，整次拒绝 |
| 取消绑定审批 | 否 | 拒绝 | 拒绝 |
| 不恢复审批，给角色直接授予接口 7 | 是 | 允许 | 通过 |
| 随后停用接口 7 | 否 | 拒绝 | 拒绝 |

额外把模拟的 `scheduled-task.create` 强制加入角色直配，使其进入授权并集，个人技能依赖核对仍返回 `BAD_REQUEST`。表中“允许”只代表普通接口的授权方法放行，网关专属技能限制和业务数据范围还要单独复核。

因此“仅分享做法”应复用接收人原有权限去核对所需接口。若管理员确实打算同时开放业务接口，再按平台技能发布和角色授权流程办理，两种操作应分开展示。

### 05 同一句提问在两类历史结果中的编号

[SessionCatalog](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionCatalog.java#L69) 从原始日志生成展示记录和可回查原文。构造带 `ATTR_MESSAGE_TURN` 的提问与回答，调用 [SessionTranscript.turns](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L103) 及 [visibleMessages](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/session/SessionTranscript.java#L68)，对比两种输出。

| 输入的历史 | 展示用提问编号 | 可回查原文的轮次 |
|---|---|---|
| A、B 两轮，观察 B | `turn-1` | B 的问题和回答都为 `orig-B` |
| 只给相同的 B | `turn-0` | 两条仍为 `orig-B` |
| 定时执行 `run-1` | `scheduled-run-1` | `orig-S`，另有执行编号 `run-1` |

缩短输入是人为构造的对照，实际用户记录不在这次检查范围内。反馈定位建议由服务端从原消息补充原始轮次，结合会话归属、原回答标识核查。对定时消息保留执行编号。另行测试带确认、同一问题对应多条回答及跨账号查看。

### 13 现有连接测试能证明什么

直接调用 [WorkbenchController.probe](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L160)，仅替换 `Model.stream` 为返回固定文本块的内存实现。读取返回对象的状态和字段，不走 HTTP、管理员鉴权或供应商。

| 模拟返回 | 方法返回状态 | 返回字段 |
|---|---|---|
| `OK`、完全无关的 `17 apples`，分别调用 | 均为 200 | `requestId`、`latencyMs` |
| 仅空格、空响应流、40,001 个字符，分别调用 | 均为 503 | `error`、`requestId` |

[拼接响应](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/web/WorkbenchController.java#L200)会限制文本长度。通过连接测试仅说明本次拿到了可处理的非空文本。建议保留原含义，另用业务题核对接口、参数、数据完整性和答案。即使把测试加强到必须返回 `OK`，也不能说明会选对指标。

### 17 输入框能否保护已有草稿

从 [ChatView.vue](../../web/src/views/ChatView.vue#L122) 用 TypeScript 语法树取出当前 `saveSkill` 与 `prefillPersonal` 两个函数原文，在内存用 Vue 的 `ref` 和弹窗、焦点替身运行。空输入框没有询问，预填文字含传入的原轮次编号，聚焦一次。有原草稿时取消覆盖，原文和面板保持不变，聚焦零次。确认覆盖后替换文本、关闭面板、聚焦一次。

收藏和建议可以复用该预填交互。收藏普通问法要直接预填用户审阅后的文字，避免带上“保存为个人技能”的指令。本次没有挂载整个聊天页，跨设备草稿、刷新恢复和发送链路仍须单独验收。

### 04 已保存的示例是否经过业务核验

沿用 19 的内存权限和接口登记，只允许普通接口 `demo.query`。调用 [PersonalCommands.saveSkill](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L134)，用内存替身接收 `newSkill` 参数并模拟回读。新建时省略版本和会话来源，用五次独立调用核对。

- 声明依赖 `demo.query`，示例写两条仅首尾空格不同的 `missing.endpoint  metric_key=missing`。结果为 `CREATE`，写入参数只保留一条示例，依赖仍只有 `demo.query`。
- 把 `missing.endpoint` 放进声明依赖，或声明已登记但未获授权的 `demo.query2`，两次都返回 `BAD_REQUEST`，没有请求保存。
- 将示例改成纯空格或 1,201 个字符，分别触发 [列表文本校验](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L283)，两次都没请求保存。

这说明示例会清理空白、去重并校验长度，依赖会查注册和权限。单凭保存成功无法判断示例对应的接口或指标是否可用。个人问法可以保留灵活表达。组织需要标记“已核验”的方案时，另外保存应调用的接口、可接受的参数和预期结果，拿 13 的题验证。没有让任何模型解释示例，也没有执行示例里的业务指令。
