# 月报查看和导出拆开后，谁还能操作

[返回本轮总览](research-choice-trials.md) · [原方案对照](product-decision-options.md#12-技能发布影响) · [第二轮授权核对](research-permissions-workspace.md#第二轮调用核对)

**拆分前后都有 4 人能直接调用导出接口，但已有 1 人失去资格、另有 1 人新获得资格。** 两次独立配置之间，先加新授权会短暂变成 5 人，先移除旧绑定会暂时只剩 2 人。只看总数就会把这些变化全部漏掉。

本轮验证 12 技能发布影响和 11 权限诊断，并讨论对 19 团队共享、H-07 业务范围的影响。以下导出是合成接口，只算调用资格。没有生成报告、执行导出或更改现有确认规则。

## 哪些人能导出

模拟一项已有的普通平台技能“医生月报”，初始只绑定 `doctor.performance`。另建已经发布的“导出”技能，绑定虚构写接口 `test.export`，暂时还没有角色获得它。编号代表合成账号。表中只统计启用账号。

| 编号 | 已有权限 | 拆分后 |
|---|---|---|
| 1 | 查看月报 | 只能查看 |
| 2 | 两个角色均可查看，另有导出岗位角色 | 能查看，也能经独立技能导出。按一个人统计 |
| 3 | 查看月报，另一个角色直配导出接口 | 仍能直接导出，没有独立导出技能 |
| 4 | 查看月报，另一个普通技能也绑定导出接口 | 仍能直接导出，没有独立导出技能 |
| 5 | 只有导出岗位角色 | 获得导出资格，没有月报查看技能 |
| 6 | 账号停用，仍有查看角色 | 排除在启用账号统计之外 |
| 7 | 观察员角色和月报有配置记录，`can_view=false` | 两项都不能用 |

[授权服务](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L80)合并角色直配接口和可用技能的接口。不传技能编码时查并集，传了编码还要验证能否触发这个技能、目标接口是否属于它。下表每格列出通过对应判定的账号编号。“直调”指不带技能编码调用普通接口。

| 按顺序完成的操作 | 直调查看 | 直调导出 | 通过月报导出 | 通过独立技能导出 |
|---|---|---|---|---|
| 月报只含查看 | 1、2、3、4 | 3、4 | 无 | 无 |
| 停用月报，在停用期间发布含导出的新版 | 无 | 3、4 | 无 | 无 |
| 启用新版月报 | 1、2、3、4 | 1、2、3、4 | 1、2、3、4 | 无 |
| 归档，随后恢复，两个时点分别检查 | 无 | 3、4 | 无 | 无 |
| 再启用月报 | 1、2、3、4 | 1、2、3、4 | 1、2、3、4 | 无 |
| 给导出岗位授予独立技能 | 1、2、3、4 | 1、2、3、4、5 | 1、2、3、4 | 2、5 |
| 从月报移除导出绑定，完成拆分 | 1、2、3、4 | 2、3、4、5 | 无 | 2、5 |
| 停用导出接口 | 1、2、3、4 | 无 | 无 | 无 |
| 重新启用导出接口 | 1、2、3、4 | 2、3、4、5 | 无 | 2、5 |
| 撤销导出岗位的独立技能 | 1、2、3、4 | 3、4 | 无 | 无 |

[草稿发布](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L92)允许更新停用技能，[更新语句](../../management-service/src/main/resources/com/djzy/assistant/management/repo/JdbcSkillRepositoryMapper.xml#L40)保留原有状态。[归档后恢复](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillLifecycle.java#L56)也先回到停用状态。管理员在停用时发布，真正改变调用资格的是后续启用。应同时提示“本次发布立即生效的变化”和“将来启用时按当前角色估算的变化”。

**反向操作对照。** 从月报同时含两项接口开始，先移除导出绑定，再授予独立技能。中途只剩 3、4 能直接导出，2 号暂时失权。最后仍为 2、3、4、5。将导出岗位对独立技能的可见性改成关闭、再打开，直调名单分别是 3、4 和 2、3、4、5。归档再删除独立技能后，角色授权和接口绑定均已移除，仍可查到 1 条发布版本记录。

**账号状态单独核对。** [角色查询](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L9)不筛账号状态。只调授权方法时，停用的 6 号与 1 号结果相同。[请求认证](../../common/web/src/main/java/com/djzy/assistant/common/web/auth/JwtUserContextResolver.java#L39)另查账号是否启用。不能据此推断停用账号可以登录。另测了两项系统限制，直接给角色授予定时管理技能在[角色配置](../../management-service/src/main/java/com/djzy/assistant/management/service/RoleSkillAdminService.java#L57)被拦下，普通技能绑定 `scheduled-task.list` 在[校验草稿](../../management-service/src/main/java/com/djzy/assistant/management/service/SkillDraftService.java#L266)时被拒绝。

## 怎么预览一次配置变更

以上述拆分为例，建议在管理端按动作分别列出以下结果。每行独立计算，人员可能重合。

| 应告知管理员的变化 | 新增 | 失去 | 保留 |
|---|---|---|---|
| 直接导出 | 5 | 1 | 2、3、4 |
| 用月报技能导出 | 无 | 1、2、3、4 | 无 |
| 用独立技能导出 | 2、5 | 无 | 无 |

对 2 号而言，普通接口调用资格还在。若保存的流程明确指定通过月报技能导出，该路径已经失效。无法从这张表判断模型届时会选哪个技能，也不据此推算受影响的定时计划数。

- **统一方案**　管理服务沿用[发布预览](../../web/src/views/admin/SkillDraftEditor.vue#L266)，把同一份账号、角色、技能、接口关系与拟修改内容交给共用授权逻辑，按账号主键去重。列出新增、失去、仍有其他来源的人数和指定技能路径的变化。启停、恢复、角色授权也显示影响。先批量取必要关系，避免逐人调用网关。预览标明计算时间、草稿修订和预计生效状态，提交时仍复核实际条件。若两个配置必须同时生效，管理服务需要提供一次提交，在同一个短事务内复核并更新两个关系，保留双方配置审计。试验中是分次提交，尚未验证原子变更或并发读取。
- **小改方案**　沿用[现有角色授权](../../management-service/src/main/java/com/djzy/assistant/management/service/RoleSkillAdminService.java#L53)和发布操作。先列涉及的角色、绑定、启停状态及可能保留的授权来源，不报未经核实的人数。由管理员明确能否接受 1 号延后收权或 2 号暂时失权。若两者都不能接受，单靠调整操作顺序无法满足。
- **建议**　查看和导出面向不同岗位时，优先从独立技能开始。若已有混合技能，先查其他授权来源。只允许一部分查看者导出时，特别核对 3、4 的旁路和 5 的业务范围。拆开技能本身不能强制先查看再导出，也不能要求所有导出必须带这个技能编码。

## 从一次失败能还原多少

另起一份初始样本，1 号只有查看角色。通过 [网关调用入口](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L99)请求只读接口，使用真实[审计切面](../../gateway/src/main/java/com/djzy/assistant/gateway/web/PermissionAuditAspect.java#L47)写库，再由[管理端查询](../../management-service/src/main/java/com/djzy/assistant/management/audit/JdbcAuditQueryRepository.java#L75)按链路号回读。8 次调用共触达模拟下游 5 次，权限审计共 8 行，每次调用记录数不同。

| 调用条件 | HTTP | 到下游次数 | 本次权限审计 |
|---|---|---|---|
| 直接查看 | 200 | 1 | ALLOW，角色 viewer |
| 带月报技能查看 | 200 | 1 | ALLOW，角色 viewer |
| 超过限速 | 429 | 0 | 0 行 |
| 下游超时 | 504 | 1 | 先 ALLOW，再 DENY，原因 DOWNSTREAM_TIMEOUT |
| 下游返回错误 | 500 | 1 | 仅 ALLOW |
| 指定本人未获准的独立技能 | 403 | 0 | DENY，原因 SKILL_NOT_TRIGGERABLE |
| 下游处理中将查看角色改成观察员 | 200 | 1 | ALLOW，角色 observer |
| 随后用观察员身份再请求 | 404 | 0 | DENY，原因 ENDPOINT_NOT_FOUND_OR_FORBIDDEN |

- [限速](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L159)早于 `decideApiCall`。本次 429 没有权限审计行，单查此表无法得知用户是否发起过请求。
- [网关放行](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L226)发生在调用下游前，[超时异常](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L254)另记一条拒绝。只看最后一条会把超时当成拒权，只看 ALLOW 也无法证明业务成功。
- [审计切面](../../gateway/src/main/java/com/djzy/assistant/gateway/web/PermissionAuditAspect.java#L85)在控制器结束时重新查询角色。人为换角后，写入的是返回时的观察员。该行无法证明观察员曾获准查看。[记录结构](../../common/platform/src/main/java/com/djzy/assistant/common/permission/PermissionAuditEntry.java#L12)不单列技能编码，本次范围字段均为 `{}`。仅靠这些行无法区分前两次调用，也无法还原业务范围。

**统一方案**　将判定当时实际使用的角色及授权来源、请求指定的技能、判定阶段与业务结果分开记录。网关负责调用资格和发送状态，业务服务负责实际数据范围。授权时未读取的内容标为未知，避免事后补查并当作历史事实。诊断只向具备相应管理权限的人显示必要信息。

**小改与建议**　先沿[已有请求号和链路号](../../management-service/src/main/resources/com/djzy/assistant/management/audit/JdbcAuditQueryRepositoryMapper.xml#L4)关联工具调用、权限与业务审计，保留同一次请求的多条事件。把“当时查到的记录”和“现在重新核对的资格”分开展示。不能核实的原因明确写出，不为诊断重放业务请求。本次仅实测权限审计，未证明其他记录能够补全每个缺口。

## 共享步骤与业务范围

**19 团队共享。** [个人技能依赖检查](research-skills-quality.md#19-分享流程可能改变哪些权限)按接收人自己的资格核对，任何一个依赖不可用时会[拒绝整次保存](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/memory/PersonalCommands.java#L168)。若只是分享月报做法，建议只提供脱敏步骤。1 号缺导出资格时，可先预览去掉导出步骤和相应依赖的查看版，确认后保存。若要统一维护同一份团队流程，读取时复核成员关系并按调用人授权执行。只有明确要新增业务授权时才走平台发布和角色分配。把步骤直接改成带导出绑定的平台技能会改变 1、2 的资格。

**H-07 业务范围。** 若某岗位只能看合计，业务服务需在给模型返回内容前限制明细、筛选和导出。一个算例是两个重叠分组分别有 6 人和 5 人，合计 80 和 69。若知道两组只相差哪一位医生，就能算出其数值为 11。即便单组都达到 5 人，仍无法靠人数门槛保证个人值不可推知。这是讨论用算例，未观察到真实泄露。

建议先由业务方确定可比维度、是否允许任意排除个人、调岗后能否[重用旧报告](research-revocation.md)。完整方案由业务服务在汇总、下钻、导出、定时执行各入口按可信身份复核。若仅需固定汇总，可先提供经业务核准的固定分组，明细回到已有业务系统核权。沿用 [H-07](product-improvement-proposals.md#h-07-业务数据范围)，不增加平台数据范围配置页。

## 验证边界

基线 `c10dac5`。JDK 21.0.2 的 JShell 加载本机项目类和 MyBatis 映射，使用 [管理端测试结构](../../management-service/src/test/resources/schema-h2.sql)和 H2 2.3.232 的 PostgreSQL 兼容模式，每组独立内存库。14 个关键顶层类从源码在内存重编译后与加载字节一致，10 份映射文件与源文件一致。通过实际管理服务修改草稿、发布、启停、归档、删除和角色授权，按事务执行。两组分别在 11 个和 6 个时点核对 7 个账号的 4 条路径。审计组使用模拟请求、用户上下文、服务元数据、限速和下游，保留真实控制器、授权、审计切面与数据库读写。未验证真实登录、网络、生产 PostgreSQL 并发、业务权限或模型选用技能的行为。
