# AgentScope Java 分布式确认与恢复核查

核查日期：2026-11-30。范围为 AgentScope **Java**，不把 Python 实现或主分支尚未发布的能力当作当前项目可用能力。项目目前使用 2.0.3。本文是源码核查，不代表本项目已完成集成或真实多实例验收。

## 版本结论

- [官方发布页](https://github.com/agentscope-ai/agentscope-java/releases)列有 2.0.4、2.0.5 和预发布版 2.1.0-BETA1。2.0.5 是 2.0 系列维护版，发布说明称重点修复状态持久化、工具参数等问题，没有新增模块。2.1.0-BETA1 可以从 [Maven Central](https://central.sonatype.com/artifact/io.agentscope/agentscope-core/2.1.0-BETA1) 获取，但不是正式稳定版。
- **2.1.0-BETA1 标签已有值得验证的实现**：`AgentSession`、`SessionInbox`、`JournalSessionLog` 和 `AtomicSessionStorage`。不可根据当前 main 的模块布局推断 Beta 布局：Beta 标签中这些类位于 core / harness；当前 main 的 `agentscope-durable` 属于另一源码状态。
- 当前 [Service 文档](https://github.com/agentscope-ai/agentscope-java/blob/main/docs/v2/en/service/index.md)明确 Service 是预发布方案；是否引入完整控制面和托管服务需要单独评估，不能将其等同于增加一个 Java 库。main 上的文档可能领先于 Beta，不能替代对 Beta 标签的验证。

## 已有接口及实现

| 能力 | 已核查的框架实现 | 项目判断 |
| --- | --- | --- |
| 状态与版本 CAS | [2.0.3 AgentStateStore](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-core/src/main/java/io/agentscope/core/state/AgentStateStore.java) 提供 `getVersioned` / `saveIfVersion` / `supportsVersioning`；[JdbcAgentStateStore](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-extensions/agentscope-extensions-jdbc/src/main/java/io/agentscope/extensions/jdbc/state/JdbcAgentStateStore.java) 实现条件更新 | 当前项目已复用 JDBC 状态库及 CAS。非版本化存储的默认 `saveIfVersion` 会无条件保存，不能把默认实现当作安全 CAS。 |
| 会话轮次互斥 | [SessionTurnGate](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/gateway/SessionTurnGate.java) 可扩展，`LocalSessionTurnGate` 为单进程；**2.0.3 已有** [ControlPlaneSessionTurnGate](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-extensions/agentscope-extensions-aistio/src/main/java/io/agentscope/extensions/aistio/store/ControlPlaneSessionTurnGate.java)，依赖官方控制面。2.1 Beta 位于 `agentscope-extensions-controlplane` | 当前项目已有该接口的 Redis 实现。此前把框架说成只有本地实现不准确。官方控制面不可达约 30 秒时会退化到本地锁；多实例下不能依靠该退化维持全局互斥。对本项目要求应拒绝静默降级，且审查租约丢失与旧执行者继续运行的风险。 |
| 确认提交与待处理项 | [Beta AgentSession](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-harness/src/main/java/io/agentscope/harness/agent/session/AgentSession.java) 提供 `pending()`、`respond()`、`resume()`；`respond` 从待处理请求取出真实调用、核对工具调用 ID，按请求 ID 集合生成确定性命令 ID；[SessionInbox](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-core/src/main/java/io/agentscope/core/session/SessionInbox.java) 在短租约内接受命令，检查幂等键与内容一致性 | 这比只保存本项目确认快照更接近可复用的完整会话执行层。不能仅由源码推断已保证本项目所有业务幂等，需跨进程并发和故障注入测试。 |
| 持久日志与租约 | [Beta JournalSessionLog](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-core/src/main/java/io/agentscope/core/session/JournalSessionLog.java) 使用原子 CAS、owner、租约和 epoch，校验过期或被栅栏隔离的写者；[AtomicSessionStorage](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-core/src/main/java/io/agentscope/core/session/AtomicSessionStorage.java) 是可自定义的跨写者原子存储接口 | 对崩溃恢复和旧写者控制有可复用基础；栅栏保护的是相应日志写入，不能自动约束外部业务系统。 |
| 共享持久化后端 | [Beta StoreSessionStorage](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-harness/src/main/java/io/agentscope/harness/agent/session/StoreSessionStorage.java) 适配支持原子会话存储的 `BaseStore`；[JdbcStore](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-extensions/agentscope-extensions-jdbc/src/main/java/io/agentscope/extensions/jdbc/store/JdbcStore.java) 声明原子能力并提供版本条件写入 | 有利用现有 PostgreSQL 的方向；`LocalSessionStorage`、`SqliteSessionStorage` 是本地实现，不能直接当成跨节点共享方案。尚未在数据助手做 PostgreSQL PoC。 |

`AgentSession.submit` 接受幂等键；相同键需配相同输入。`resume` 会检查待确认交互，并对不确定工具结果要求先对账。`start()` 的注释指出可在应用重启后启动已持久化队列的派发。这些是 Beta 标签源码明确可见的能力；实际故障边界仍需实验，尤其是在外部接口已经执行但响应丢失的场景。[AgentSession 源码](https://github.com/agentscope-ai/agentscope-java/blob/v2.1.0-BETA1/agentscope-harness/src/main/java/io/agentscope/harness/agent/session/AgentSession.java)

## 对数据助手的建议

1. 在隔离环境对 **2.1.0-BETA1 + JDBC 共享存储**做小范围 PoC，验证两个 JVM 同时确认、重启恢复、过期写者、授权撤回和结果不确定等情形，并检查与现有 AgentScope 集成、状态数据的升级兼容。Beta 不是正式版，现阶段不建议仅凭文档升级或删除现有实现。
2. 若 PoC 满足需求，优先用 `AgentSession` / 持久会话接口替换项目中重复的暂停、命令领取和恢复逻辑，避免两套状态机长期并存；无法满足的部分记录原因再扩展。现有 2.0.3 的 `SessionTurnGate`、`AgentStateStore` 接口仍可按现有分布式实现使用。
3. 框架确认和会话一致性不等同于外部业务写入恰好一次。网关仍需按可信用户和接口元数据实时授权；根据用户后续决定，不默认计算参数或文件摘要。需要可靠恢复的业务动作再按需结合幂等键、事务性意图记录和对账。外部服务不支持幂等时不能宣称恰好一次。
4. 目前项目的 CAS 确认领取在领取后、执行前崩溃会卡住，不能称为自动恢复；它应作为过渡能力，直到替代方案通过故障测试。

## 2026-11-30 隔离 PoC

建立独立的 [agentscope-session-poc](../../tools/agentscope-session-poc/README.md)，依赖 2.1.0-BETA1，不修改项目生产依赖。使用临时 PostgreSQL 18 和 JDBC 共享存储测试：两个独立 JVM 同时提交相同持久化确认命令，重新读取只有一条；相同命令标识但内容不同时被拒绝；租约过期后旧 writer 不能续租。实际 AgentScope HITL 测试在单 JVM 中重建 agent/session 后恢复待确认项并成功执行；两个框架实例同时确认时测试工具只执行一次。

这些结果支持继续评估 Beta，但不证明完整跨 JVM HITL、进程崩溃后的自动恢复、权限撤销、业务接口幂等或网关集成已经可靠。首次使用每次新建 JDBC 连接的测试数据源时真实 HITL 测试超时；改为连接池后通过。该观察不构成性能基准。尚未开展与现有 2.0.3 会话状态的迁移兼容验证。
