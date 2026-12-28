# 停机补跑、报告引用与原聊天定位

[第十轮总览](research-counterexamples.md) · [第九轮结果](research-delivery-views.md)

**建议先核实删除计划与失联恢复的先后顺序。** 如果执行节点领到任务后失联，用户在恢复前删了计划，这一期仍可能重新变为“排队中”。领取时要求计划存在，所以它无法再执行。下面还验证了五个会影响用户判断的场景。基线 `c10dac5`，使用合成数据和本地依赖，未访问业务库、真实服务或付费模型。监测、看板、报告编辑和嵌入均为候选设计，实验针对它们将复用的现有能力。

## 停机后能否知道期间发生过异常（06）

用户问“现在还异常吗”和“停机期间有没有异常”，需要的数据不同。[计划入队](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L226) 对 `latest` 会跳到最近一期并[记下跳过的起点](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L139)。用实际 Java 方法、替身时钟和内存游标连续扫描，上海时间 2026 年 8 月 1 日至 5 日每天 08:00，应在 5 日 08:01 补跑。结果 `all` 依次登记 1、2、3、4、5 日，`latest` 只登记 5 日，跳过起点为 1 日 08:00。这里验证的是登记时间，能否查到对应日期的业务事实还取决于数据源。

假设停机前正常，逐日只有正常或异常两种状态。枚举五天的 32 种序列，统计相邻两天中从正常转为异常的次数，第一天以前视为正常。

| 需要回答的问题 | 结果 |
|---|---|
| 第五天是否异常 | 只要第五天数据完整，当天即可判断 |
| 五天内是否出现过异常 | 15 种序列中间异常、最后正常，仅看末日会漏掉 |
| 每次进入异常都提醒一次 | 16 种序列至少进入两次。若每个异常日都发，19 种序列会多发 |
| 例如正常、异常、异常、正常、异常 | 要提醒两次，提醒日为第 2、5 天。逐日发会多发第 3 天，只看最后会漏第 2 天 |

这些数字描述枚举范围，不能当成实际发生概率。即使生成五次执行，如果接口只查“今天”，五次读到的也可能都是同一份结果。

**推荐**复用计划游标，监测端按原定窗口取可验证的业务数据，结合前一状态识别每次进入异常，按规则、范围和进入异常的期次去重。一次补发可合并多段异常，省去逐期调用模型。缺期显示观测缺口，不能默认为正常。**小改**仅支持当前状态提醒，沿用 `latest` 并展示跳过范围，维护简单，无法回答期间是否发生过异常。验收时用上表样例重复补跑两次，再移除第 4 天，要求不重复推送、不把缺失日推断成恢复。

## 删除计划后，过期的一期还能回到队列吗（07）

[删除计划](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L139)保留[执行历史](../../deploy/migrations/V40__agent_scheduled_tasks.sql#L17)，只[取消已经排队的期次](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L128)。[恢复扫描](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskJob.java#L24)先交给[对话服务](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L302)核实写入、完整回复和确认状态。符合重试条件时，[重新排队](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L238)检查领取批次、权限、时限和写入标记，没有检查计划是否存在。[下次领取](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L149)却要求计划存在且未暂停，[过期扫描](../../agent-service/web/src/main/resources/com/djzy/assistant/agentweb/scheduled/ScheduledTaskMapper.xml#L228)也不再处理排队记录。

实验选一条首次领取、处于 `starting`、已过期 1 分钟的记录，已占用 5 分钟，预算 15 分钟。假设账号仍有权，尚未尝试写入，已排除完整回复和待确认。分别调用删除与重排方法。

| 操作顺序 | 可核对的结果 |
|---|---|
| 先重排、再删除 | 重排后可被选中。删除时变成 `cancelled` |
| 先删除、再重排 | 删除后仍是 `starting`，随后重排返回成功，转成 `queued`，累计 300000 毫秒、恢复 1 次。领取查不到，再次重排返回失败 |
| 已尝试写入，或处于待确认 | 直接调用重排方法返回失败。不能由此推断完整恢复流程会怎样结案 |
| 仅暂停计划 | 在候选方案中可重排但选不到。恢复计划后可选到，暂停和删除需要分开处理 |

**为什么只补一条存在性检查仍不够。** 临时在内存 SQL 中给重排加 `EXISTS`，删除已提交时能挡住重排。再用两条连接，A 锁定并删除计划、取消队列 0 行，暂不提交。B 仍读到计划，重排成功并提交。A 最后提交，留下无计划、不可领取的排队记录。改让 B 先调用已有的 `lockTask`，A 未提交时 B 等到实验设置的 250 毫秒锁等待上限，回滚后等 A 提交再查，计划已不存在。

**推荐**沿用[会话忙时延后执行](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L297)的加锁顺序。在确认本次可安全重排后，用一个短事务按创建者锁计划，再按当前领取批次更新执行记录。计划已删除时按批次结为取消，已处理或被接管的记录不再改写。保留原有已写、待确认和结果未知的核实路径。调用方要区分已取消、已重排和确实不能重试，避免把取消再记成失败。**小改**只加存在性判断能挡住已提交的删除，但有上述竞争窗口，且[现有调用方](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L322)会把重排失败按中断处理，不建议单独采用。

实验使用 H2 2.3.232 PostgreSQL 模式和项目 MyBatis XML。按迁移构造内存表，适配用户编号及后续字段，简化授权数据，时钟函数改用当前事务时间，共享锁改为更新锁。领取仅执行候选查询，去掉 PostgreSQL 专用的跳锁语句。**尚需在目标 PostgreSQL 用两条独立连接**互换提交顺序，走完整恢复、领取与结案路径，覆盖写入中断、暂停再恢复、旧批次迟到和撤权。验收要求是删除后无不可领取的遗留队列，且不重放已尝试的写操作。

## 预览今天执行，保存时为何变成明天（08）

[我的计划](../../web/src/views/MyPlansView.vue#L81)预览和保存发送同一条规则。服务端[预览](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L131)和[修改](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L119)分别[取当前时间](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L191)，只接受未来的落点。使用 Java 21、Spring 6.2.1 的真实方法，以替身提供上海时间 2026 年 8 月 1 日 07:59:59 预览、08:00:00 保存。

| 输入 | 预览 | 保存结果 |
|---|---|---|
| 只填 `08:00` | 8 月 1 日 08:00 | 8 月 2 日 08:00 |
| 每月 1 日 `0 0 8 1 * *` | 8 月 1 日 08:00 | 9 月 1 日 08:00 |
| 明确 `2026-08-01T08:00:00+08:00` | 8 月 1 日 08:00 | 拒绝已过去的明确日期 |

[保存响应](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/MyPlansController.java#L51)已经返回[实际下一次、时区和生效范围](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTaskEndpoints.java#L241)，[页面](../../web/src/views/MyPlansView.vue#L104)目前仅使用通用提示再刷新列表。**推荐**计划页与聊天都以服务端返回值展示实际日期、时区、对已生成期次的影响。跨过预览时间时写明“保存时已过 8 月 1 日 08:00，下次为 9 月 1 日 08:00”。保留只填时分已过自动顺延的约定，无需增加确认。**小改**先在页面提示实际下一次，少改一处但聊天与页面的解释仍可能不同。验收覆盖表中三行、无预览直接保存、只填已过的 `12:01` 自动排到次日。

## 复制失败回复时，警告是否一起带走（16）

[后端重建定时消息](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledChatHistory.java#L33)把错误和正文拆成不同事件。[前端处理事件](../../web/src/lib/turn.ts#L204)后，[复制按钮](../../web/src/components/TurnBlock.vue#L239)在有正文且未运行时可见，[复制方法](../../web/src/components/TurnBlock.vue#L104)只取正文。用十种执行状态分别配“已有正文”和“无正文”，共 20 组。正文假设为“七月下降 30%”，同时给出模拟附件。实际 Java 投影结果交给项目 TypeScript 方法，剪贴板用内存替身。

| 状态 | 有正文时的结果 |
|---|---|
| 排队、启动、运行 | 隐藏未发布回复 |
| 成功 | 正文及附件事件，复制得到正文 |
| 取消、失败、超时、结果未知 | 页面有错误提示，附件事件被隐藏。复制只剩“七月下降 30%” |
| 待确认 | 保留确认卡，复制仍只有正文 |
| 已人工核实 `resolved` | 前端为 `done`，复制得到正文和核实说明。无正文时也能单独复制说明 |

上述构造验证了输入存在时的显示路径，未统计真实执行留下草稿的频率。**推荐**报告编辑入口按服务端已发布结果和对应来源版本判断可用性，不能只检查页面的 `done` 或是否有字。保留用户核对过程的能力，复制未完成内容时带上状态、时间和原回复引用。**小改**在当前复制方法附上非成功状态，成本低，但现有 `resolved` 和成功都可能显示为 `done`，要准确区分还需后端传递业务状态。验收重放 20 组，核对未完成文字不会被当成正式报告，人工核实说明不会被误当成数据正文。

## 看板按哪天、几点统计（18）

[一次性时分](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L199)先将当天时分转换为带时区的时刻，已过时在该时刻上加一天。[周期规则](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/scheduled/ScheduledTasks.java#L219)由 Spring 计算。沿用上面的 Java 预览与保存实验，改用纽约时区，观察两次时钟切换。

| 输入与时钟 | 一次性时分 | 同时分的每日 Cron |
|---|---|---|
| 2026 年 3 月 8 日，06:10Z 预览、07:35Z 保存 `02:30` | 当天不存在 02:30，预览为当天 03:30。保存时排到 **次日 03:30** | 两次均排到次日 02:30 |
| 2026 年 11 月 1 日，05:15Z 预览、06:15Z 保存 `01:30` | 预览为当天 01:30−04:00，保存时排到次日 01:30−05:00 | 保存时仍能排到当天第二个 01:30−05:00 |

前一例中 `plusDays(1)` 把已经调整过的 03:30 带到次日。后一例明确指定 `2026-11-01T01:30:00-05:00` 则预览与保存均指向第二个时刻。参考 JDK 的 [ZonedDateTime](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/ZonedDateTime.html) 和 [ZoneRules.getValidOffsets](https://docs.oracle.com/en/java/javase/21/docs/api/java.base/java/time/zone/ZoneRules.html#getValidOffsets(java.time.LocalDateTime))。

**推荐**按业务时区和统计期间聚合看板，用实际期次标识与带偏移的时间展开执行明细。相同统计期间的多次生成不能直接相加。只填时分顺延到次日时用用户输入的原始时分重新构造。不存在或重复的本地时刻采用哪次，预览和保存需明示，明确偏移则尊重输入。**小改**先在执行列表补时区和偏移，能分清两次 01:30，但不能修正次日时间和报表重复汇总。验收要求两次同名时间能区分，同一业务日的同一份指标仅计一次，春季顺延后的次日恢复用户指定的 02:30。

## 已打开聊天时，从业务系统跳转到另一条回复（22）

[导航锁](../../web/src/views/ChatView.vue#L58)生效时，[打开历史会话](../../web/src/views/ChatView.vue#L243)立即返回。[路由监听](../../web/src/views/ChatView.vue#L639)只监听会话号和轮次号。锁解除不会再次触发它，[后台轮询](../../web/src/views/ChatView.vue#L321)也只检查当前会话。这里讨论同一页面实例上的地址变化，新开标签页另算。

用项目 Vue 的响应式机制、原监听函数与打开会话的前置判断，分别让发送、确认、停止、切换临时模式对应的锁生效。初始打开 A，每次改地址后等待下一次 Vue 更新。通过入口后只记录目标，不发送请求。四种锁得到相同结果。

| 锁定期间的地址变化 | 现有逻辑 | 直接把锁也加入监听 | 只保留尚未处理的最后一次跳转 |
|---|---|---|---|
| 先 B 后 C | 停在 A | 打开 C | 只打开 C |
| B 后撤掉目标 | 停在 A | 停在 A | 停在 A |
| 全程无地址变化 | 无请求 | 额外刷新 A | 无请求 |
| 仍是 A，换目标轮次 | 未触发定位 | 刷新 A | 刷新 A 并交给原定位逻辑 |

**推荐**只在地址发生变化且被锁阻挡时保留最近目标，撤销、页面销毁时清空。解锁后核对当前地址和用户访问权，复用[原会话请求与轮次定位](../../web/src/views/ChatView.vue#L265)，明确显示无法访问或找不到回复。**小改**锁定时提示用户稍后重新打开，避免自动刷新，但要多一次操作。直接监听锁每轮都会多刷一次历史，不建议。以上只验证了请求入口次数，真机还要核对滚动位置、后退、目标无权访问、页面卸载和原对话流不中断。
