package com.djzy.assistant.runtime.agentscope;

import com.djzy.assistant.spi.AgentTurn;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.SandboxContext;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.SandboxIsolationKey;
import io.agentscope.harness.agent.sandbox.SandboxLease;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import io.agentscope.harness.agent.sandbox.layout.WorkspaceEntry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 准备每轮沙箱、提供产物读取并清理轮末沙箱状态。 */
final class SandboxLifecycle {
    private static final Logger log = LoggerFactory.getLogger(SandboxLifecycle.class);
    private final SandboxSettings sandbox;
    private final AgentStateStore stateStore;
    private final Path workspace;
    private final String agentName;

    /** out 是宿主机的上传暂存目录，独立于 SDK 归档。 */
    private final SandboxArtifactMount artifactMount;

    /** 探容器的超时：本机 docker CLI 的正常回话时间是几十毫秒，20 秒已经非常宽松。 */
    private static final int CONTAINER_PROBE_TIMEOUT_SECONDS = 20;

    /**
     * 「这台容器还在不在」的探针：在就返回它的状态（running / exited / created…），查不到返回 {@code null}。
     *
     * <p>做成字段而不是静态方法的理由只有一条：**用例得能换掉它**——否则每个用例都要真去叫一次
     * docker（CI 上没有 Docker，用例就得整体跳过，而跳过等于没测）。
     */
    private Function<String, String> containerStatusProbe = SandboxLifecycle::dockerContainerStatus;

    /** 供用例注入假探针；生产代码不要用（见 {@link #containerStatusProbe}）。 */
    void setContainerStatusProbeForTest(Function<String, String> probe) {
        this.containerStatusProbe = probe == null ? SandboxLifecycle::dockerContainerStatus : probe;
    }

    SandboxLifecycle(SandboxSettings sandbox, AgentStateStore stateStore, Path workspace, String agentName) {
        this.sandbox = sandbox;
        this.stateStore = stateStore;
        this.workspace = workspace;
        this.agentName = agentName;
        String root = sandbox.workspaceSnapshots() == null ? "sandbox-artifacts" : "sandbox-session-artifacts";
        this.artifactMount = sandbox.enabled() ? new SandboxArtifactMount(workspace.resolve(root)) : null;
    }

    /**
     * SandboxManager 在执行锁内先尝试恢复旧容器，找不到状态才按本轮快照创建新容器。
     * 快照模式始终从当前会话或定时期次的文件归档开始，不能续用同一聊天里上次留下的容器。
     * 在拿锁之后、SDK 读状态之前清除容器记录，不碰会话消息或文件归档。
     */
    DockerFilesystemSpec agentFilesystem() {
        DockerFilesystemSpec spec = sandbox.toFilesystemSpec();
        if (sandbox.workspaceSnapshots() == null) return spec;
        SandboxExecutionGuard guard = sandbox.executionGuard() == null
                ? SandboxExecutionGuard.noop() : sandbox.executionGuard();
        SessionSandboxStateStore containers = new SessionSandboxStateStore(stateStore, agentName);
        spec.executionGuard(key -> {
            SandboxLease lease = guard.tryEnter(key);
            try {
                containers.delete(key);
                return lease;
            } catch (IOException | RuntimeException e) {
                lease.close();
                throw new IllegalStateException("无法清除上一轮的沙箱容器状态", e);
            }
        });
        return spec;
    }

    /** 每轮只创建一个 Save，随当前上下文交给 SDK，不写进共享 Agent。 */
    SandboxWorkspace.Save prepareSandbox(RuntimeContext ctx) {
        if (!sandbox.enabled()) {
            return null;
        }
        DockerFilesystemSpec spec = sandbox.toFilesystemSpec();
        SandboxWorkspace.Save save = null;
        String artifactKey = ctx.getUserId();
        if (sandbox.workspaceSnapshots() != null) {
            String scheduledRunId = ctx.get(AgentTurn.ATTR_SCHEDULED_RUN);
            artifactKey = SandboxArtifactMount.sessionKey(ctx.getUserId(), ctx.getSessionId(), scheduledRunId);
            save = Objects.requireNonNull(sandbox.workspaceSnapshots().open(
                    ctx.getUserId(), ctx.getSessionId(), ctx.get(CallAttributes.TURN_ID), scheduledRunId));
            spec.snapshotSpec(save);
        } else {
            resetSandboxStateIfContainerGone(ctx);
        }
        ctx.put(SandboxContext.class, withArtifactMount(spec.toSandboxContext(workspace), ctx, artifactKey));
        return save;
    }

    /** 读文件与挂载使用同一隔离键，模型只能提供 out 子路径。 */
    private SandboxContext withArtifactMount(SandboxContext context, RuntimeContext ctx, String artifactKey) {
        if (artifactMount == null || artifactKey == null || artifactKey.isBlank()) {
            return context;
        }
        try {
            Path userDir = artifactMount.prepareUserDir(artifactKey);
            WorkspaceSpec workspace = context.getWorkspaceSpec().copy();
            Map<String, WorkspaceEntry> entries = workspace.getEntries() == null
                    ? new LinkedHashMap<>()
                    : new LinkedHashMap<>(workspace.getEntries());
            entries.put(SandboxArtifactMount.CONTAINER_DIR, artifactMount.entry(userDir));
            workspace.setEntries(entries);
            SandboxContext mounted = SandboxContext.builder()
                    .client(context.getClient())
                    .clientOptions(context.getClientOptions())
                    .workspaceSpec(workspace)
                    .snapshotSpec(context.getSnapshotSpec())
                    .isolationScope(context.getIsolationScope())
                    .releasePolicy(context.getReleasePolicy())
                    .build();
            ctx.put(CallAttributes.SANDBOX_ARTIFACT_READER,
                    (SandboxArtifactReader) path -> artifactMount.read(artifactKey, sandbox.workspaceRoot(), path));
            return mounted;
        } catch (Exception e) {
            // 少挂一个目录会改变归档范围。快照模式下终止本轮，避免 out 被误当成普通文件保存。
            if (sandbox.workspaceSnapshots() != null) {
                throw new IllegalStateException("工作区工件目录挂载失败，沙箱未启动", e);
            }
            log.warn("沙箱工件目录挂载失败，本轮无法按路径上传文件：{}", e.toString());
            return context;
        }
    }

    /**
     * 探一下上一轮的沙箱状态还能不能用：**能用就留着（续用同一台容器），不能用才清掉**。
     *
     * <p><b>2026-09-27 改了行为，原因是一条真机证据</b>：原来这里是无条件清掉——当时的理由写在台账 L-20 里
     * （「容器一轮一个、不清的话第二轮看不到技能脚本」）。但真机日志揭示了更底下的一个 bug：
     * 框架给沙箱状态用的槽位号是路径式的（{@code sandbox/user/<agentId>/<userId>}），JDBC 状态库
     * （{@code JdbcAgentStateStore}）拒绝含 {@code /} 的槽位号，于是沙箱状态**从来就没写进去过**
     * （见 {@code PlatformAgentStateStore} 类注释里的「第二个洞」）。也就是说：L-20 观察到的
     * 「第二轮没有脚本」是**状态存不下来**的后果，而"清掉"只是把这件事变得看起来像设计。
     *
     * <p>状态能存下来之后，正确行为就回到框架的设计上（{@code SandboxManager#acquire} 的第 3 优先级）：
     * 读回上一轮的状态 → {@code resume} 同一台容器 → {@code AbstractBaseSandbox#start} 走
     * <b>Branch A：workspace preserved</b> —— 容器里上一轮生成的文件**还在**。
     * 这一条恰恰是「先生成文件、用户确认后再上传」必须的：确认会把一轮拆成两轮，容器每轮重建的话，
     * 第二轮连文件都找不到（2026-09-27 实测：模型只能把 base64 分几次打印出来再拼，拼出来的 xlsx 是坏的）。
     *
     * <p>什么时候还是要清：**容器真的没了**（Docker 重启、{@code docker prune}、手工删过）。
     * 那时状态里指向的容器 id 已经查不到，续用等于让框架去 {@code docker start} 一台不存在的容器——
     * {@code SandboxLifecycleMiddleware} 会把这种失败往上抛，整轮直接挂掉。所以这里问一次 Docker：
     * 容器还在就留着，查不到就清掉，让框架按全新沙箱处理（起容器 + 应用工作区 + 重新投影）。
     *
     * <p>问不到答案时（docker 命令不可用、容器状态读取异常）**倾向保留**：这是框架的原生行为，
     * 而且真出问题时下一轮的错误信息里会明明白白写着容器 id，比"悄悄换了一台新容器"好查。
     *
     * <p>注意清的是**沙箱状态**（框架自己的 {@code _sandbox_state} 槽位），不是会话状态——
     * 聊了什么在另一把键上，照样跨实例、跨轮次（见类注释里 A/B/C 那一段）。
     */
    private void resetSandboxStateIfContainerGone(RuntimeContext ctx) {
        try {
            Optional<SandboxIsolationKey> key = SandboxIsolationKey.resolve(IsolationScope.USER, ctx, agentName);
            if (key.isEmpty()) {
                return;
            }
            SessionSandboxStateStore sandboxState = new SessionSandboxStateStore(stateStore, agentName);
            String containerId = persistedContainerId(sandboxState, key.get());
            if (containerId == null) {
                // 没有可续用的记录（第一次用、或上一轮没存下来）：本轮本来就是全新容器，不需要清。
                return;
            }
            String status = containerStatusProbe.apply(containerId);
            if (status != null) {
                log.debug("[sandbox] 上一轮的容器 {} 还在（status={}），续用：容器里上一轮的文件保留", containerId, status);
                return;
            }
            // 容器查不到：留着这条状态的话，框架会去 start 一台不存在的容器，整轮直接失败。
            sandboxState.delete(key.get());
            log.info("[sandbox] 上一轮的容器 {} 已经不在了，清掉沙箱状态，本轮起一台新容器", containerId);
        } catch (Exception e) {
            log.warn("沙箱状态检查失败（这一轮容器里可能没有技能脚本）：原因={}", e.toString());
        }
    }

    /**
     * 本轮跑完就把沙箱状态作废：**下一轮不许复用这一轮那条状态**。
     *
     * <h2>为什么必须作废</h2>
     * 这一轮结束（{@code SandboxLifecycleMiddleware#releaseForCall}）时框架做两件事：先把状态写回
     * （{@code SandboxManager#persistState}：里面记着本轮那台容器 id 与 {@code workspaceProjectionHash}），
     * 再把容器停掉并删除（{@code SandboxManager#release} → {@code shutdown} → {@code docker rm}）。
     * 于是下一条状态天生就是「指向一台已经不存在的容器」。
     *
     * <p>框架在下一轮读回这条状态后走的是恢复路径：容器查不到 → 新建一台空的（
     * {@code DockerSandbox#doEnsureContainerRunning}），工作区按 {@code Branch D} 重来。技能投影却在
     * {@code AbstractBaseSandbox#applyWorkspaceProjectionIfChanged} 里**按内容哈希跳过**——哈希记在
     * 上面那条状态里，重建后的空容器于是一个文件都拿不到。后果不是"少个优化"，而是
     * **容器里没有技能脚本**：模型照着技能文档给的 {@code /workspace/skills/<技能>/scripts/...}
     * 去执行，得到的是一句 {@code No such file or directory}（2026-09-27 真机实测，用例
     * {@code SandboxDockerEndToEndTest} 里「第二轮」那一段钉住了框架这个行为）。
     *
     * <h2>为什么放在「本轮结束」而不是「下一轮开头」</h2>
     * 下一轮开头那次清理（{@link #resetSandboxStateIfContainerGone}）与框架的
     * {@code releaseForCall} 存在**先后不可控的竞争**：同一个用户的甲轮还没释放、乙轮已经在准备，
     * 甲轮随后写回的状态会把乙轮刚清掉的那条复活。放在本轮结束——也就是框架写回之后——这个窗口
     * 才关得上（同一个用户同时只有一轮在沙箱里，跨实例由 H-11 那把执行锁保证）。
     *
     * <p>代价：跨轮"续用同一台容器"的能力没了（{@code Branch A} 永远走不到）。这不是新增的损失——
     * 容器本来就在每轮结束时被删掉，那条路一直是断的；真正跨轮要活着的是**产物**，那走的是
     * 宿主机工件目录的 bind mount（{@code SandboxArtifactMount}），与沙箱状态无关。
     *
     * <p>失败只记日志：清不掉最多是下一轮容器里没有技能脚本，不该把这一轮已经跑完的结果带塌。
     */
    void forgetSandboxState(RuntimeContext ctx) {
        // 快照模式在执行锁内清理 SESSION 槽位，不在轮末锁外再改动它，也不触碰 USER 槽位。
        if (!sandbox.enabled() || sandbox.workspaceSnapshots() != null) return;
        try {
            Optional<SandboxIsolationKey> key = SandboxIsolationKey.resolve(IsolationScope.USER, ctx, agentName);
            if (key.isEmpty()) {
                return;
            }
            new SessionSandboxStateStore(stateStore, agentName).delete(key.get());
        } catch (Exception e) {
            log.warn("沙箱状态没清掉（下一轮的容器里可能没有技能脚本）：原因={}", e.toString());
        }
    }

    /** 上一轮留下的状态里记着的那台容器 id；没有状态 / 解析不出来时返回 {@code null}。 */
    private static String persistedContainerId(SessionSandboxStateStore sandboxState, SandboxIsolationKey key)
            throws Exception {
        Optional<String> json = sandboxState.load(key);
        if (json.isEmpty() || json.get().isBlank()) {
            return null;
        }
        SandboxState state = new DockerSandboxClient().deserializeState(json.get());
        if (state instanceof DockerSandboxState docker) {
            String containerId = docker.getContainerId();
            return containerId == null || containerId.isBlank() ? null : containerId;
        }
        return null;
    }

    /** 问 Docker 这台容器还在不在；在就返回它的状态（running / exited / created…），查不到返回 {@code null}。 */
    private static String dockerContainerStatus(String containerId) {
        try {
            Process process = new ProcessBuilder(
                            "docker", "inspect", "--format", "{{.State.Status}}", containerId)
                    .redirectErrorStream(true)
                    .start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (!process.waitFor(CONTAINER_PROBE_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                return null;
            }
            return process.exitValue() == 0 && !out.isBlank() ? out : null;
        } catch (Exception e) {
            return null;
        }
    }
}
