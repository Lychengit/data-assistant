# 已经读过技能和接口，改权限多久生效

[返回本轮总览](research-design-checks.md) · [上一轮查看与导出拆分](research-access-options.md) · [权限诊断和发布影响候选](research-permissions-workspace.md#11-权限诊断)

**已经读过月报技能，仍要在每次调用时检查当时的权限。** 实测撤掉唯一授权后，原来的工具说明仍写着可以查绩效，但再次查询被拦下。若等请求已经交给模拟业务服务才撤权，那次查询照常返回，下一次被拦下。两者的区别在于变更提交时，请求执行到了哪一步。

还有一个容易误判的现象。管理员只停用了绩效接口，并未删除月报技能里的接口绑定，Agent 看到的依赖列表却变成了空数组。要解释技能为什么不能用，先把“配置里要求什么”和“现在能调用什么”分清。

## 为什么技能详情看不出接口停用

给一个合成用户授权普通技能“医生月报”，只绑定 `doctor.performance`。改变一个条件后，分别读取管理端详情、`skill_details`、网关目录。另给同一人增加健康的 `doctor.list`，核对是否还影响其他查询。

| 条件 | 管理端的月报绑定 | 月报技能详情的 dependencies | 只授权月报时的目录 | 另有医生列表时的目录 |
|---|---|---|---|---|
| 接口正常 | 绩效 | 绩效 available | 200，有绩效 | 200，两项都可选 |
| 模拟目录缺少绩效摘要 | 绩效 | 绩效 unavailable | 503 | 200，列表可选，绩效列为暂不可用 |
| 只停用绩效接口 | 绩效 | 空数组 | 200，无可选接口 | 200，只有列表，暂不可用清单为空 |
| 启用接口后从技能里移除绑定并发布 | 无 | 空数组 | 200，无可选接口 | 200，只有列表，暂不可用清单为空 |

只授权月报的对照中，停用和重新启用接口时，月报版本始终为 1，重新启用后依赖立即恢复为 available。移除绑定再发布则变为版本 2。版本变化也可能来自文字修改，无法单凭版本号判断哪项依赖发生了变化。

- [管理端查绑定](../../management-service/src/main/resources/com/djzy/assistant/management/service/SkillLifecycleMapper.xml#L6)保留已批准的停用接口。用这份清单配合[接口登记查询](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcApiRegistryMapper.xml#L4)，试验中停用时能查出 `doctor.performance=false`，解绑后清单为空。
- [实际授权查询](../../common/persistence/src/main/resources/com/djzy/assistant/common/persistence/JdbcPermissionRepositoryMapper.xml#L19)先过滤 `a.enabled = TRUE`。[网关组装技能依赖](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L110)使用的正是过滤后的编号集合。因此即使后面有[标注 disabled 的分支](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L126)，稳定停用的这条记录也已被筛掉。这里仅说明本次数据库路径，不能据此断言并发变更时该分支永远到不了。
- [目录入口](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L98)在没有健康候选、且存在暂不可用的普通接口时返回 503。表中 503 那一格是直接调用技能详情与目录分别取得的结果。[正常轮次先取目录](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L68)，目录失败会中止此次工具装配，不能假设模型还读到了那份技能详情。

## 哪一步决定本次能否继续

固定同一个 Agent 工具调用器、用户、会话、轮次和追踪号。先用 `interface_details` 读取接口说明及指标候选，再通过管理服务提交变更。每个 `call_interface` 单独生成请求号。下表都是各自独立发起的对照请求，程序没有在失败后自动改成直调。

| 变更发生在什么时刻 | 实际结果 | 能解释什么 |
|---|---|---|
| 读完详情后，撤销唯一的月报授权 | 指定月报和直调都是 404，再读两种详情均被拒绝 | 旧目录和已经读到的说明不保留资格 |
| 另一个技能已授予绩效接口，停用月报 | 指定月报 403，直调 200。月报详情被拒绝 | 旧技能已不可触发 |
| 保留月报，但移除它的绩效绑定。另一个技能仍授权 | 指定月报 403，直调 200。月报详情仍可读 | 这条路径已失效，不能把“能读技能”当作“所有旧步骤都能跑” |
| 改由角色直接授权，再撤销月报授权 | 指定月报 403，直调 200。继续撤销角色直配后直调 404 | 剩余授权来源决定直调资格 |
| 本次调用正在取元数据时撤销唯一授权 | 指定月报、直调分两次验证，都为 403，均未转发 | 初次检查已通过，转发前复核再次拦截 |
| 本次调用正在取元数据时停用接口 | 404，内部记录 ENDPOINT_REGISTRATION_CHANGED，未转发 | 注册状态也会再查 |
| 模拟业务服务收到调用后才撤销唯一授权 | 本次 200，紧接着的下一次 404 | 请求发出后的撤权无法通过入口复核追回本次响应 |
| 授权不变，模拟网关读到新的接口契约 | 原调用器两条路径均为 409，重新读详情后均为 200 | 需重新核对参数，不能按缺权限处理 |

[聊天服务装配工具](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L789)和[创建调用器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/service/ChatService.java#L887)是不同步骤。调用器会[保留模型已读的契约版本](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L352)，并在[提交请求时附上版本](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L309)。网关先[查现在可用的接口及登记状态](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L109)，随后[复核指定技能或授权并集](../../gateway/src/main/java/com/djzy/assistant/gateway/web/GatewayDataController.java#L178)，再比较契约版本。[技能与直调判定](../../common/platform/src/main/java/com/djzy/assistant/common/permission/AuthorizationService.java#L96)也解释了两种 403 的区别。

还有一个交错情形。[接口目录和技能摘要](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L66)分两次取得。如果恰好在两次读取之间撤销唯一授权，这次生成的工具说明仍列出绩效接口，技能已经消失。此时直调 404，下一次重新装配目录就看不到该接口了。因此，刷新说明可以减少误选，执行授权仍以网关判定为准。

### 查指标候选时也有时间差

[取契约和取字段候选](../../gateway/src/main/java/com/djzy/assistant/gateway/web/EndpointDetailsController.java#L55)在 Agent 看来是一次请求，网关会为[字段候选重新核对可用接口](../../gateway/src/main/java/com/djzy/assistant/gateway/core/AuthorizedInterfaceCatalog.java#L177)。在模拟返回契约时撤掉唯一授权，候选服务收到 0 次请求，工具仍拿到契约，同时带 `optionsError`。若等候选服务已收到请求时才撤权，则拿到了这次模拟候选。两种情况下下一次实际查询均为 404。没有候选值和暂时无法核实候选值需要分开表达。

## 方案怎么选

**统一方案，适合让 Agent 自己看懂缺哪一步。** 保留现有执行授权查询。网关在确认用户有权读该技能后，另按技能查询已批准的配置依赖，批量对照注册状态和服务目录。已停用、元数据暂不可用、已实际移除分别表达。只有正常且已授权的接口能进入可调用清单。若普通用户无权获知停用资源的名称，只给出“有依赖不可用”，具体接口和原因留给管理员。成本是维护两种读取用途，并验证普通技能、系统专属技能、后台任务的可见边界。

**小改方案，适合先解决管理员排障。** 复用已经验证的管理端绑定与接口启停查询，展示“仍绑定、已停用”和“已从当前版本移除”。对照[请求当时的审计](research-access-options.md#从一次失败能还原多少)与当前配置。Agent 仍无法仅凭空数组解释历史原因。[当前映射](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/gateway/GatewayToolPlane.java#L572)会把网关 404 记为内部原因 `API_NOT_REGISTERED`，排查时也不能由此断定接口不存在。

**建议先做管理端诊断。** 若经常出现“明明有月报技能，为什么少了一项”，再选统一方案。无论选哪条，均不自动删除指定技能编码重试。用户指定按月报执行时，应告知这条流程当前不可用。若业务还要求调岗瞬间连已发出的敏感名单都不得交付，需要另行确定业务端查数与交付时的复核规则。不能靠延长事务或每步重载整个工具目录保证这一点。

## 证据边界

基线 `c10dac5`。用 JDK 21.0.2、H2 2.3.232 PostgreSQL 兼容模式和[原测试结构](../../management-service/src/test/resources/schema-h2.sql)建立三组独立内存样本。前两组共 29 次 `call_interface`，12 次转发给内存下游。第三组仅对照健康接口和管理端可见状态。使用真实 Agent 工具装配与调用器、三个网关控制器、管理服务、授权与 MyBatis 查询。Mockito 代替 HTTP 客户端，把序列化请求送到控制器。合成身份，模拟限速、元数据、候选和业务响应。18 个顶层类内存重编译字节与加载版本一致，10 份 Mapper 与源文件一致。

变更在替身的指定步骤内提交，测的是顺序边界，没有测量真实集群的传播秒数。项目 HTTP 客户端中[业务元数据有 30 秒缓存](../../gateway/src/main/java/com/djzy/assistant/gateway/core/HttpInterfaceCatalogClient.java#L33)，本次直接切换模拟契约版本，409 只证明网关已经读到新版时的行为。未接触项目库、真实账号、外部业务或大模型，未验证真实登录、模型如何选工具、网络中断和业务服务的数据范围。
