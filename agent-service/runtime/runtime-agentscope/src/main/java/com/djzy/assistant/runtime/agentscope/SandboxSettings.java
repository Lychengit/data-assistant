package com.djzy.assistant.runtime.agentscope;

import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.SandboxExecutionGuard;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerFilesystemSpec;
import java.util.List;

/**
 * 将容器镜像、资源限制、隔离范围和工作区设置转换为 AgentScope 的 Docker 配置。
 *
 * <p>整轮工作区沙箱由 {@code agent-service.sandbox.*} 配置，默认关闭。启用后容器提供主文件系统，
 * 大结果等需要跨实例读取的目录按 {@link #sharedPrefixes} 路由到共享存储。
 * 技能正文由网关提供，配置共享前缀不会自动下发技能。
 *
 * <p>技能脚本独立使用 {@code agent-service.skill-script.*} 配置。受控工具为每次调用准备独立的暂存目录，
 * 只向临时容器提供本次已授权的附件与启动脚本。两种模式均不向模型开放通用 Shell 工具。
 *
 * <p><b>整轮沙箱的跨实例执行锁</b>（H-11，见 {@link #executionGuard}）。
 * 框架在启动前按隔离范围获取执行锁，释放后解锁。启用快照时每个会话独立，
 * 大结果共享路由仍按用户授权，避免影响跨会话按引用续读。
 *
 * <p><b>为什么路由前缀要写死成一小撮、而不是"整个工作区一把梭"</b>：框架的路由按前缀逐条匹配，
 * 而且要按目录边界写（{@code skills/}），写成 {@code /} 一条都匹配不上（实测，见台账 L-15）。
 *
 * @param enabled 是否启用容器沙箱（默认 false）
 * @param image 容器镜像；镜像不存在时框架会自己拉（{@code docker run} 的行为）
 * @param workspaceRoot 容器里的工作区根目录（框架默认 {@code /workspace}）
 * @param memoryBytes 单容器内存上限（字节）；null = 不限制
 * @param cpuCount 单容器 CPU 上限；null = 不限制
 * @param network 容器接入的网络名；null/空 = 框架使用 --network=none
 * @param sharedPrefixes 继续走共享库的工作区前缀（目录边界写法）
 * @param executionGuard 跨实例执行锁，关闭整轮沙箱时不启用
 * @param workspaceSnapshots 非空时由平台按账号和会话提供快照
 */
public record SandboxSettings(
        boolean enabled,
        String image,
        String workspaceRoot,
        Long memoryBytes,
        Long cpuCount,
        String network,
        List<String> sharedPrefixes,
        SandboxExecutionGuard executionGuard,
        SandboxWorkspace workspaceSnapshots) {

    /** 不接入会话快照的独立容器。 */
    public SandboxSettings(boolean enabled, String image, String workspaceRoot, Long memoryBytes, Long cpuCount,
                           String network, List<String> sharedPrefixes, SandboxExecutionGuard executionGuard) {
        this(enabled, image, workspaceRoot, memoryBytes, cpuCount, network, sharedPrefixes, executionGuard, null);
    }

    /** 默认镜像：够小、够通用，且一定拉得到（本机实测过）。 */
    public static final String DEFAULT_IMAGE = "ubuntu:22.04";

    /** 框架自己的默认工作区根目录（{@code SandboxClientOptions#getWorkspaceRoot}）。 */
    public static final String DEFAULT_WORKSPACE_ROOT = "/workspace";

    /**
     * 默认要路由回共享库的前缀。
     *
     * <p>前缀必须使用目录边界写法（带结尾斜杠）。大结果路径接入路由不代表转存功能已启用。
     */
    public static final List<String> DEFAULT_SHARED_PREFIXES = List.of("skills/", "large_tool_results/");

    private static final SandboxSettings OFF = new SandboxSettings(
            false, DEFAULT_IMAGE, DEFAULT_WORKSPACE_ROOT, null, null, null, DEFAULT_SHARED_PREFIXES, null);

    /** 归一化空值：配置里留空的项目按默认值处理，省得每个用到它的地方都判一次。 */
    public SandboxSettings {
        image = (image == null || image.isBlank()) ? DEFAULT_IMAGE : image;
        workspaceRoot = (workspaceRoot == null || workspaceRoot.isBlank())
                ? DEFAULT_WORKSPACE_ROOT
                : workspaceRoot;
        sharedPrefixes = (sharedPrefixes == null || sharedPrefixes.isEmpty())
                ? DEFAULT_SHARED_PREFIXES
                : List.copyOf(sharedPrefixes);
        // 沙箱关着的时候锁没有意义（压根不会有容器），统一按「不锁」处理：
        // 免得出现「配置里写着关沙箱、却因为传了个锁而占着一条数据库连接」这种说不清的状态。
        executionGuard = enabled ? executionGuard : null;
        workspaceSnapshots = enabled ? workspaceSnapshots : null;
    }

    /** 关闭整轮工作区沙箱，不影响独立技能脚本容器。 */
    public static SandboxSettings disabled() {
        return OFF;
    }

    /**
     * 翻译成框架的 Docker 沙箱装配对象。
     *
     * <p>整轮工作区的隔离配置：
     * <ul>
     *   <li><b>关掉框架的默认投影</b>（{@code workspaceProjectionEnabled(false)}）：那套的做法是
     *       「把**这台实例**的工作目录打 tar 塞进容器」，多副本下每台机器的目录内容都不一样，
     *       还可能包含不应交给容器的文件。整轮工作区保持关闭投影，只有独立技能脚本调用
     *       {@link #toProjectingFilesystemSpec()} 时才投影受控暂存目录。</li>
     *   <li><b>自带一个只有根目录的 WorkspaceSpec</b>：框架默认的那个根是 {@code /workspace}，
     *       这里交给我们自己的配置值，免得"配置里写了根目录、实际却不是那个"。</li>
     *   <li>快照按轮绑定到 {@link SandboxLifecycle} 准备的上下文，共享配置只保留隔离范围和容量限制。</li>
     * </ul>
     */
    public DockerFilesystemSpec toFilesystemSpec() {
        DockerFilesystemSpec spec = new DockerFilesystemSpec().image(image).workspaceRoot(workspaceRoot);
        if (memoryBytes != null) {
            spec.memorySizeBytes(memoryBytes);
        }
        if (cpuCount != null) {
            spec.cpuCount(cpuCount);
        }
        if (network != null && !network.isBlank()) {
            spec.network(network);
        }
        spec.isolationScope(workspaceSnapshots == null ? IsolationScope.USER : IsolationScope.SESSION);
        if (workspaceSnapshots != null) {
            // SandboxManager 在构建 Agent 时固定 client，仅替换本轮 SandboxContext 无法限制归档大小。
            spec.client(new WorkspaceDockerClient(workspaceSnapshots.maxBytes()));
        }
        spec.workspaceProjectionEnabled(false);
        WorkspaceSpec workspace = new WorkspaceSpec();
        workspace.setRoot(workspaceRoot);
        spec.workspaceSpec(workspace);
        // 跨实例执行锁（H-11）：交给框架，它会在 acquire 之前拿锁、release 之后再松开。
        // 不设的话框架就是 noop（不锁），同一个用户的两轮并发会各起一个容器、互相覆盖状态。
        if (executionGuard != null) {
            spec.executionGuard(executionGuard);
        }
        return spec;
    }

    /** 只投影本次调用暂存目录下的 skills 子目录，内容由受控脚本工具在授权后写入。 */
    public DockerFilesystemSpec toProjectingFilesystemSpec() {
        DockerFilesystemSpec spec = toFilesystemSpec();
        spec.workspaceProjectionEnabled(true);
        spec.workspaceProjectionRoots(List.of("skills"));
        return spec;
    }

    /** 日志用的一行摘要（启动时打一次，方便对照"这台实例到底开没开沙箱"）。 */
    public String describe() {
        if (!enabled) {
            return "关闭（每轮工作区使用常规文件系统）";
        }
        return "开（镜像 " + image + "，工作区 " + workspaceRoot + "，共享前缀 " + sharedPrefixes
                + "，跨实例执行锁 " + (executionGuard == null ? "关" : "开") + "）";
    }
}
