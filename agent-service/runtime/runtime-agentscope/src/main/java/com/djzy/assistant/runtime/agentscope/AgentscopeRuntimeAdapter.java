package com.djzy.assistant.runtime.agentscope;

import com.djzy.assistant.spi.AgentEvent;
import com.djzy.assistant.spi.AgentEventType;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.AgentRuntimePort;
import com.djzy.assistant.spi.AgentSession;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.ConfirmDecision;
import com.djzy.assistant.spi.PendingConfirmationException;
import com.djzy.assistant.spi.RuntimeCapabilities;
import com.djzy.assistant.spi.RuntimeMismatchException;
import com.djzy.assistant.spi.RuntimeMisconfiguredException;
import com.djzy.assistant.spi.Snapshot;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.djzy.assistant.spi.tool.EndpointToolPolicy;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.UserMessage;
import io.agentscope.core.model.ModelHttpException;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.journal.ThreadJournalStore;
import io.agentscope.core.journal.InMemoryThreadJournalStore;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

/**
 * 默认运行时实现（ADR-18 二次修订 / ADR-31 基线 / ADR-32）。
 *
 * <p>装配外壳用 {@link HarnessAgent}，内包 core {@code ReActAgent}；业务工具通过平台调用，
 * 配置共享工作区时提供受限的转存结果读取工具。
 *
 * <p>危险默认值提醒（ADR-33 ①）：{@code HarnessAgent} 默认文件系统是 {@code LocalFilesystemWithShell}
 * （{@code sh -c} 直接跑在应用服务器上），因此本适配器必须关闭命令能力，
 * 即使开启整轮沙箱，也不向模型开放通用 Shell 工具。技能脚本由 {@code agent-service.skill-script.enabled}
 * 独立控制，授权通过后由 {@code run_skill_script} 在本次调用的临时容器中执行，禁止回退到宿主机。
 *
 * <h2>多副本下这个类怎么工作（T1-06）</h2>
 *
 * <p><b>agent 是共享的，会话状态是分段的。</b> 这正是框架自己的用法：一个 agent 实例服务所有用户，
 * 每次调用开始时按 {@code RuntimeContext} 里的 {@code (userId, sessionId)} 把**这一段**的状态装进来、
 * 结束时写回状态库，同一段的并发调用由框架串行化。所以「换实例接着聊」不需要我们额外做什么：
 * 另一台机器上的同一个 agent 会从同一份状态库里把这个会话读出来（B 成立）。
 *
 * <p>共享的粒度是「**工具面 + 模型 + 迭代上限**」这一把键（见 {@link #agentKey}）：
 * 这三样在框架里是 agent 级字段，改不了，也不该改。而每轮都变的东西——系统提示词、平台回调、
 * 本轮 id 与截止时间——一律放进 {@code RuntimeContext} 按调用传递（见 {@link CallAttributes}）。
 *
 * <p>于是这里有一组**必须成对**的改动，少一个就会退化成「一台机器只能服务一个人」：
 * ① agent 不再 per-session 新建（{@link SharedAgentPool}）；
 * ② 工具对象不再持有发起者的回调（{@link PlatformToolAdapter} 从调用上下文取）；
 * ③ 系统提示词走中间件按轮注入（{@link PerCallSystemPrompt}），不烤进 agent。
 *
 * <p>会话状态按用户和会话保存在状态库。启用共享工作区后，转存的大结果按用户隔离，
 * 同一用户换节点或换聊天仍能凭路径分段读取。平台技能正文由 {@code skill_details} 通过网关按需获取。
 *
 * <p>整轮沙箱由 {@code agent-service.sandbox.enabled} 控制，默认关闭。开启后，容器提供本轮的主文件系统，
 * 需要跨实例共享的前缀继续走共享库（见 {@link SandboxSharedRoutes}）。
 */
public final class AgentscopeRuntimeAdapter implements AgentRuntimePort {

    private static final Logger log = LoggerFactory.getLogger(AgentscopeRuntimeAdapter.class);
    private static final com.fasterxml.jackson.databind.ObjectMapper TOOL_KEY_MAPPER = new com.fasterxml.jackson.databind.ObjectMapper();

    public static final String RUNTIME_ID = "agentscope";
    private static final String RUNTIME_VERSION = "2.1.0-beta2";

    /**
     * agent 名。**必须只在这里写一次**：框架用它当 agentId，而共享库的命名空间是
     * {@code agents/<agentId>/users/<用户>/<段>}。各实例必须使用相同的名称才能找到已转存的大结果。
     */
    public static final String AGENT_NAME = "doctor-data-assistant";

    /**
     * 共享 agent 的缓存上限。
     *
     * <p>键的取值空间是「工具面 × 模型 × 迭代上限」，正常情况下是个位数（几个角色各一份）；
     * 给 32 是留足余量。上限的意义是**兜底**：管理端反复换模型 / 反复改授权会让旧键变冷，
     * 这里满了就淘汰并 {@code close()}，内存与框架静态注册表都不会随历史变更无限长。
     */
    private static final int MAX_CACHED_AGENTS = 32;

    private final ModelProvider modelProvider;
    private final AgentStateStore stateStore;
    private final ThreadJournalStore journalStore;
    private final Path workspace;

    /**
     * 共享工作区存储。{@code agent-service.workspace-store=jdbc} 时，由平台提供 PostgreSQL 工作区。
     *
     * <p>没有共享存储时关闭大结果转存和读取，避免模型取得只在单台机器上有效的路径。
     * 整轮沙箱开启时，还需要将大结果目录显式路由到共享存储。
     */
    private final BaseStore workspaceStore;

    /**
     * 整轮工作区沙箱设置，默认 {@link SandboxSettings#disabled()}。关闭整轮沙箱不影响按次执行技能脚本。
     */
    private final SandboxSettings sandbox;

    private final SandboxLifecycle sandboxLifecycle;

    /**
     * 一次性确认凭据的登记口（§19.9）：用户批准写操作时用。
     *
     * <p>{@code NONE} = 不登记（等同改造前：写操作在网关 G3 处 403 {@code CONFIRM_REQUIRED}）。
     */
    private final ConfirmRegistrar confirmRegistrar;

    private final SharedAgentPool agents = new SharedAgentPool(MAX_CACHED_AGENTS);

    /** 使用本地工作区，关闭整轮沙箱及大结果转存。 */
    public AgentscopeRuntimeAdapter(ModelProvider modelProvider, AgentStateStore stateStore, Path workspace) {
        this(modelProvider, stateStore, workspace, null, SandboxSettings.disabled());
    }

    /**
     * 带共享工作区的构造器（H-04）。
     *
     * @param workspaceStore 多实例共用的工作区存储；{@code null} = 不共享（等同上面那个构造器）
     */
    public AgentscopeRuntimeAdapter(
            ModelProvider modelProvider, AgentStateStore stateStore, Path workspace, BaseStore workspaceStore) {
        this(modelProvider, stateStore, workspace, workspaceStore, SandboxSettings.disabled());
    }

    /**
     * 全量构造器（H-05）。前几个构造器都是它的简写形式，缺省就是"不开沙箱"。
     *
     * @param sandbox 沙箱设置；{@code SandboxSettings.disabled()} = 不开（等同上面几个构造器）
     */
    public AgentscopeRuntimeAdapter(
            ModelProvider modelProvider,
            AgentStateStore stateStore,
            Path workspace,
            BaseStore workspaceStore,
            SandboxSettings sandbox) {
        this(modelProvider, stateStore, workspace, workspaceStore, sandbox, ConfirmRegistrar.NONE);
    }

    /**
     * 全量构造器（H-05 + §19.9 的写操作确认）。
     *
     * @param confirmRegistrar 写操作确认凭据的登记口；{@code null} = {@link ConfirmRegistrar#NONE}
     */
    public AgentscopeRuntimeAdapter(
            ModelProvider modelProvider,
            AgentStateStore stateStore,
            Path workspace,
            BaseStore workspaceStore,
            SandboxSettings sandbox,
            ConfirmRegistrar confirmRegistrar) {
        // 仅供脱离 Spring 的内存测试使用，不让 SDK 在测试进程写本机 SQLite。
        this(modelProvider, stateStore, workspace, workspaceStore, sandbox, confirmRegistrar,
                new InMemoryThreadJournalStore());
    }

    /** 服务装配显式传入共享的原生日志库。连接失败直接抛错，不回落至本机。 */
    public AgentscopeRuntimeAdapter(
            ModelProvider modelProvider, AgentStateStore stateStore, Path workspace, BaseStore workspaceStore,
            SandboxSettings sandbox, ConfirmRegistrar confirmRegistrar, ThreadJournalStore journalStore) {
        this.journalStore = java.util.Objects.requireNonNull(journalStore);
        this.confirmRegistrar = confirmRegistrar == null ? ConfirmRegistrar.NONE : confirmRegistrar;
        this.modelProvider = modelProvider;
        this.stateStore = stateStore;
        this.workspace = workspace;
        this.workspaceStore = workspaceStore;
        this.sandbox = sandbox == null ? SandboxSettings.disabled() : sandbox;
        this.sandboxLifecycle = new SandboxLifecycle(this.sandbox, stateStore, workspace, AGENT_NAME);
    }

    @Override
    public String id() {
        return RUNTIME_ID;
    }

    @Override
    public String version() {
        return RUNTIME_VERSION;
    }

    @Override
    public RuntimeCapabilities capabilities() {
        return new RuntimeCapabilities(true, true, true, true, false, false, true);
    }

    @Override
    public AgentSession start(AgentRunRequest request) {
        // 按当前工具定义和模型配置复用 Agent。会话和工具调用器仍绑定本次请求。
        HarnessAgent agent = agentFor(request);
        return new AgentscopeSession(request.sessionId(), agent, request);
    }

    /**
     * 取这把键对应的共享 agent（没有就建一个）。
     *
     * <p>为什么「建」这件事值得缓存：{@code build()} 要扫技能目录、读 tools.json、装十几个中间件，
     * 而它装出来的东西**只跟工具面/模型/迭代上限有关**——跟「谁在用、哪一轮」无关。
     * 原来每次 {@code start()} 都建一个，等于每轮都付一次装配成本，还会在框架的静态
     * {@code GracefulShutdownManager} 里越堆越多（L-06）。
     */
    private HarnessAgent agentFor(AgentRunRequest request) {
        var model = modelProvider.prepare(request);
        return agents.get(agentKey(request, model.key()), () -> buildAgent(request, model.build().get()));
    }

    /**
     * 共享键 = 工具面 + 模型 + 迭代上限。
     *
     * <p>三样东西的取舍：
     * <ul>
     *   <li><b>工具面</b>：工具是注册在 agent 的 Toolkit 上的，看不见的接口不能留在上面（越权）。
     *       使用完整工具定义而不是 32 位 hashCode；不同定义不能因哈希碰撞复用同一实例。</li>
     *   <li><b>模型</b>：模型是 agent 级字段，由部署配置决定（ADR-14）。用
     *       {@link ModelProvider#modelKeyFor} 拿它的身份而不是对象本身，管理端换供应商后
     *       下一轮自然用新的（旧键变冷被淘汰）；</li>
     *   <li><b>迭代上限</b>：同样是 agent 级字段。</li>
     * </ul>
     *
     * <p>**刻意不在键里**：{@code userId} / {@code sessionId}（那才是每次调用的东西，
     * 框架按它们各自装一份状态）与系统提示词（每轮都变，走中间件注入）。
     */
    private String agentKey(AgentRunRequest request, String modelKey) {
        try {
            List<String> definitions = new ArrayList<>();
            for (ToolSpec spec : request.tools().all()) definitions.add(TOOL_KEY_MAPPER.writeValueAsString(spec));
            definitions.sort(String::compareTo);
            return TOOL_KEY_MAPPER.writeValueAsString(Map.of(
                    "model", modelKey, "maxIters", request.maxIters(), "tools", definitions));
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalStateException("无法安全构造工具面缓存键", e);
        }
    }

    private HarnessAgent buildAgent(AgentRunRequest request, io.agentscope.core.model.Model model) {
        // 从框架装配层接入模型、共享状态和按轮注入的系统提示词。
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(AGENT_NAME)
                .model(request.tools().find(com.djzy.assistant.spi.tool.AnalysisScope.TOOL).isPresent()
                        ? new AnalysisModel(model) : model)
                .maxIters(request.maxIters())
                .stateStore(stateStore)
                .threadJournalStore(journalStore)
                // 原始问答只写入共享日志，禁止框架在进程日志里再次打印用户文本。
                .enableAgentTracingLog(false)
                // 工作目录钉在平台 workspace-dir 下（只放运行痕迹，会话状态在 PG）：HarnessAgent 默认按 cwd 建 .agentscope/，
                // 实测会把会话原文与「记忆账本」写进应用启动目录（仓库根），既是数据外泄也是仓库污染。
                .workspace(workspace)
                // 系统提示词按轮注入：它每轮都变（今天/本月 + 本轮接口清单），见 PerCallSystemPrompt。
                .middleware(new PerCallSystemPrompt())
                // 模型不直接调用通用壳工具。
                // 上下文由 SDK 压缩。关闭原生长期记忆写入及本机文件副本，用户偏好由平台管理。
                .disableMemoryTools()
                .disableMemoryHooks()
                .compaction(CompactionConfig.builder().flushBeforeCompact(false).build())
                .disableTranscript()
                .disableSessionPersistence()
                .disableWorkspaceContext()
                .disableAtPathExpansion()
                .disableFilesystemTools()
                // 子代理一律关掉：它们会自己调模型、自己用工具，绕开平台的工具白名单与审计（ADR-31 基线）。
                .disableSubagents()
                .disableDynamicSubagents();
        // 大结果转存依赖共享工作区；启用每轮沙箱时，还要确认结果目录确实路由到共享存储。
        boolean sharedResults = workspaceStore != null && (!sandbox.enabled()
                || sandbox.sharedPrefixes().stream().anyMatch(p -> SharedResultReader.PREFIX.equals(p)
                        || SharedResultReader.DIRECTORY.equals(p)));
        if (!sharedResults) {
            builder.disableToolResultEviction();
            log.warn("共享工作区或大结果共享路由未启用：工具结果转存和读取不可用");
        }
        // 模型不得直接拼任意命令；技能脚本只能通过平台注册的受控工具执行。
        builder.disableShellTool();
        builder.disableDynamicSkills().disableDefaultWorkspaceSkills();
        if (sandbox.enabled()) {
            // 整轮沙箱用容器作为主文件系统。跨实例使用的大结果等目录必须逐个配置共享路由，
            // 会话快照隔离容器文件；大结果路由仍按用户授权，允许同一用户跨会话续读。
            builder.filesystem(sandboxLifecycle.agentFilesystem());
            if (workspaceStore != null) {
                for (Map.Entry<String, AbstractFilesystem> route : SandboxSharedRoutes.build(
                                workspaceStore, workspace, AGENT_NAME, IsolationScope.USER, sandbox.sharedPrefixes())
                        .entrySet()) {
                    builder.filesystemRoute(route.getKey(), route.getValue());
                    log.info("沙箱共享路径：{} 仍然读共享库（其余路径在容器里）", route.getKey());
                }
            } else {
                log.warn("沙箱已启用，但 agent-service.workspace-store 仍是 none：大结果无法跨节点续读");
            }
        } else if (workspaceStore != null) {
            // USER 让同一用户可在不同聊天中读取自己的转存结果。SESSION 会阻断跨会话读取，
            // GLOBAL 会让不同用户共用存储空间。
            builder.filesystem(new RemoteFilesystemSpec(workspaceStore)
                    .isolationScope(IsolationScope.USER)
                    .addSharedPrefix(SharedResultReader.PREFIX));
        }
        HarnessAgent agent = builder.build();
        Toolkit toolkit = agent.getToolkit();
        // 先清空 SDK 内建工具，再注册获准的条目。即便名称相同（如 thread_history），
        // 也只能通过平台工具读取本人的可见对话，不能绕过授权读取未经筛选的原生日志。
        for (String foreign : new ArrayList<>(toolkit.getToolNames())) {
            toolkit.removeTool(foreign);
        }
        Set<String> platformToolNames = new LinkedHashSet<>();
        for (ToolSpec spec : request.tools().all()) {
            toolkit.registerAgentTool(new PlatformToolAdapter(spec));
            platformToolNames.add(spec.name());
        }
        if (sharedResults) {
            toolkit.registerTool(new SharedResultReader(agent.getWorkspaceManager().getFilesystem()));
        }
        log.info("已装配共享 agent：工具面 {} 个，模型 {}，maxIters={}", platformToolNames.size(),
                modelProvider.modelKeyFor(request), request.maxIters());
        return agent;
    }

    SandboxLifecycle sandboxLifecycle() {
        return sandboxLifecycle;
    }

    @Override
    public Flux<AgentEvent> stream(AgentSession session, AgentTurn turn) {
        AgentscopeSession agentscope = (AgentscopeSession) session;
        AgentRunRequest request = agentscope.request;
        AgentscopeEventTranslator translator = new AgentscopeEventTranslator();
        // 这一次调用的东西全部挂在 RuntimeContext 上（见 CallAttributes 的说明）：
        // 框架会带着它走完整个调用链，中间件与工具都能拿到，而 agent 实例本身保持无状态。
        var contextBuilder = RuntimeContext.builder()
                .userId(request.userId())
                .sessionId(session.sessionId())
                .put(CallAttributes.TURN_ID, turn.turnId())
                .put(CallAttributes.TRACE_ID, turn.traceId())
                .put(CallAttributes.REQUEST_ID, request.requestId())
                .put(CallAttributes.DEADLINE_EPOCH_MS, request.deadlineEpochMs())
                .put(CallAttributes.TOOL_INVOKER, request.toolInvoker())
                .put(CallAttributes.SYSTEM_PROMPT, request.systemPromptPrefix());
        // 定时期次从可信轮次属性传给整轮沙箱和按次脚本。脚本独立运行时也需要这个隔离键。
        if (turn.attributes().get(AgentTurn.ATTR_SCHEDULED_RUN) instanceof String scheduledRunId) {
            contextBuilder.put(AgentTurn.ATTR_SCHEDULED_RUN, scheduledRunId);
        }
        // 用户刚批准过的写操作（§19.9）：把这一轮的一次性确认凭据带上，网关 G3 会消费它。
        // **取一次就清掉**：凭据是一次性的，留在会话上只会让后面几轮拿着废凭据去撞 403。
        String confirmIdForTurn = agentscope.takeConfirmIdForTurn();
        if (confirmIdForTurn != null) {
            contextBuilder.put(CallAttributes.CONFIRM_ID, confirmIdForTurn);
        }
        // 身份、确认凭据、时限和授权后的调用器随框架上下文传递。
        var analysis = new AnalysisMessages();
        agentscope.analysis = analysis;
        contextBuilder.put(AnalysisMessages.KEY, analysis)
                .put(com.djzy.assistant.spi.tool.AnalysisScope.KEY, analysis.scope);
        RuntimeContext context = contextBuilder.build();
        // 沙箱装配只处理已经启用每轮沙箱的场景，脚本工具另按需创建执行容器。
        SandboxWorkspace.Save snapshot = sandboxLifecycle.prepareSandbox(context);
        Msg message = buildMessage(agentscope, turn);
        Flux<AgentEvent> events = agentscope.agent
                .streamEvents(message, context)
                .contextWrite(ctx -> ctx.put(AnalysisMessages.KEY, analysis))
                .mapNotNull(event -> {
                    // 框架在**执行之前**拦下写调用、要求用户确认（§19.9）：这里把被拦下的调用记在会话上。
                    // 少了这一步，用户点确认时平台不知道该确认哪一次调用、凭据也登记不出来——
                    // 症状就是「点了确认还是 403」（2026-09-27 实测）。
                    rememberPendingConfirmation(agentscope, event, analysis.scope);
                    return translator.translate(event, session.sessionId(), turn.turnId(), turn.traceId())
                            .map(translated -> withConfirmPrompt(agentscope, translated))
                            .orElse(null);
                })
                .onErrorMap(AgentscopeRuntimeAdapter::actionableOrOriginal)
                .doFinally(signal -> analysis.close());
        if (snapshot == null) {
            return events.doFinally(signal -> sandboxLifecycle.forgetSandboxState(context));
        }
        // SDK 的 Flux.using 先 release（包含 stop 归档）再发出完成信号，归档失败只记日志。
        // 聊天服务收到终点事件就可能结算定时任务或释放待确认轮次，必须等核验通过再交付这些事件。
        // 只暂存末尾事件，前面的正文与工具进度仍实时推送。
        List<AgentEvent> ending = new ArrayList<>();
        return events.filter(event -> {
            if (ending.isEmpty() && event.type() != AgentEventType.TURN_END
                    && event.type() != AgentEventType.REQUEST_STOP) return true;
            ending.add(event);
            return false;
        }).concatWith(Flux.defer(() -> {
            snapshot.verifySaved();
            return Flux.fromIterable(ending);
        }));
    }

    /**
     * 把模型侧的 HTTP 失败翻译成「能照着做」的说明。
     *
     * <p>为什么不翻译就只能说「服务暂不可用」：模型服务用状态码区分了「你能改的」和「只能等的」。
     * 401/403/404 是前者——运维去管理端改一个字段就好；混进「请稍后再试」里，用户唯一能做的就是反复重试。
     *
     * <p>为什么在运行时这一层做：{@code ModelHttpException} 是框架里**协议无关**的接口，只暴露状态码，
     * 按状态码翻译，换成 OpenAI / Kimi / GLM / MiniMax 一样成立，
     * 接入层不必去认识任何一家供应商的异常类。
     *
     * <p>输出纪律（§20.1.6 硬约束第 7 条）：只吐**写死的常量文本**，绝不带上游响应体、URL 或密钥——
     * 上游回包是对方可控的内容，有回显请求头的可能。
     */
    static Throwable actionableOrOriginal(Throwable error) {
        Throwable cause = error;
        for (int depth = 0; depth < 8 && cause != null; depth++) {
            if (cause instanceof ModelHttpException http && http.getStatusCode() != null) {
                String message = MISCONFIGURED_BY_STATUS.get(http.getStatusCode());
                return message == null ? error : new RuntimeMisconfiguredException(message);
            }
            // 「还有一张写操作确认卡没答复」也属于**照做就能好**的一类，不能沉到兜底那句
            // 「服务暂不可用，请稍后再试」里——那句话会让用户一直重试一件永远不会成功的事。
            if (isPendingConfirmation(cause)) {
                return new PendingConfirmationException();
            }
            cause = cause.getCause();
        }
        return error;
    }

    /**
     * 框架对这种情况用的是 {@link IllegalStateException} + 一段英文说明
     * （{@code "Agent is paused for human-in-the-loop confirmation…"}）。
     *
     * <p>为什么按消息文本认、而不是按异常类型：框架没有给这一类错误专门的类型，它也**不该**有
     * ——「有待确认的写调用」是平台侧的语义（§19.9 那张卡是平台弹的）。文本匹配退化的风险很小：
     * 认不出来只是回到原来的「服务暂不可用」，不会把别的失败误判成待确认。
     */
    private static boolean isPendingConfirmation(Throwable cause) {
        if (!(cause instanceof IllegalStateException)) {
            return false;
        }
        String message = cause.getMessage();
        return message != null && message.contains("human-in-the-loop confirmation");
    }

    /** 状态码 → 给用户/运维看的、可执行的说明。 */
    private static final Map<Integer, String> MISCONFIGURED_BY_STATUS = Map.of(
            400, "模型服务拒绝了这次请求（400）：请管理员在管理端「模型供应商」页核对接口地址与模型名",
            401, "模型服务拒绝了这个密钥（401）：请管理员在管理端「模型供应商」页更新 API Key",
            403, "这个密钥没有调用该模型的权限（403）：请管理员在管理端「模型供应商」页核对模型名与账号权限",
            404, "模型服务返回「不存在」（404）：请管理员在管理端「模型供应商」页核对接口地址与模型名",
            422, "模型服务认为请求不可处理（422）：请管理员在管理端「模型供应商」页核对模型名与接口地址");

    /**
     * 用户消息的正文块：**第一块是用户原话，第二块才是平台附的「本轮上下文快照」**。
     *
     * <p>快照为什么贴在这里、而不只在系统提示词里：老会话的历史紧挨着新提问，模型会照抄自己上一轮
     * 关于能力的说法（实测见 {@link AgentTurn#ATTR_CONTEXT_REMINDER}）。贴到问题之后是唯一"比历史更近"的位置。
     *
     * <p>**为什么拆成两个块而不是拼成一整段字符串**：会话正文现在存在框架状态里，
     * 而历史会话是**从状态投影出来的**。拼成一整段的话，用户的气泡里会多出那段给模型看的快照
     * （数据污染）；拆成块之后，「第一块 = 用户原话」就是一条能照着写的规则，
     * 平台也再不需要为了显示历史去反推、切割自己当初拼进去的字符串。
     *
     * <p>快照块以换行开头：{@code Msg.getTextContent()} 用 {@code "\n"} 连接各块，
     * 于是模型看到的整段文字与改造前逐字一致（没有悄悄改变提示词）。
     */
    static List<ContentBlock> contentFor(String userText, Map<String, Object> attributes) {
        List<ContentBlock> blocks = new ArrayList<>();
        String text = userText == null ? "" : userText;
        if (!text.isEmpty()) {
            blocks.add(TextBlock.builder().text(text).build());
        }
        String reminder = reminderOf(attributes);
        if (!reminder.isEmpty()) {
            blocks.add(TextBlock.builder().text("\n" + reminder).build());
        }
        return blocks;
    }

    private static String reminderOf(Map<String, Object> attributes) {
        Object reminder = attributes == null ? null : attributes.get(AgentTurn.ATTR_CONTEXT_REMINDER);
        return reminder == null ? "" : String.valueOf(reminder).trim();
    }

    private static Msg buildMessage(AgentscopeSession session, AgentTurn turn) {
        UserMessage.Builder builder = UserMessage.builder();
        if (!session.pendingConfirmResults.isEmpty()) {
            builder.metadata(Map.of(Msg.METADATA_CONFIRM_RESULTS, List.copyOf(session.pendingConfirmResults)));
            session.pendingConfirmResults.clear();
        } else {
            // 将界面所需的元数据和用户正文一起交给框架存储。
            Map<String, Object> metadata = new LinkedHashMap<>();
            for (String key : List.of(AgentTurn.ATTR_SCHEDULED_RUN, AgentTurn.ATTR_QUESTION_AT, AgentTurn.ATTR_MESSAGE_TURN)) {
                Object value = turn.attributes().get(key);
                if (value != null) metadata.put(key, value);
            }
            if (!metadata.isEmpty()) builder.metadata(metadata);
        }
        return builder.content(contentFor(turn.userText(), turn.attributes())).build();
    }

    @Override
    public void confirm(AgentSession session, ConfirmDecision decision) {
        AgentscopeSession agentscope = (AgentscopeSession) session;
        if (agentscope.pendingConfirmPrompt == null || agentscope.pendingToolCalls.isEmpty() || agentscope.pendingEndpointCode == null
                || !agentscope.pendingConfirmPrompt.confirmId().equals(decision.confirmId())) {
            throw new com.djzy.assistant.spi.InvalidConfirmationException();
        }
        List<ConfirmResult> results = new ArrayList<>();
        for (ToolUseBlock toolCall : agentscope.pendingToolCalls) {
            results.add(new ConfirmResult(decision.approved(), toolCall));
        }
        if (decision.approved() && !agentscope.pendingToolCalls.isEmpty()) {
            // 用户批准了：**平台这时才登记那张网关认的凭据**（§19.9）。
            // 框架那套确认回答的是「要不要执行这次工具调用」，它给的 id 不是网关的 confirmId；
            // 不在这里补一张，写操作到了网关 G3 就是 CONFIRM_REQUIRED 403（2026-09-27 实测）。
            // 一次批准登记一张：一轮里出现第二次写调用会再次被拦下、再问用户一次——宁可多问，不静默放行。
            agentscope.setConfirmIdForTurn(registerConfirm(agentscope, decision));
        }
        agentscope.pendingConfirmResults.addAll(results);
        agentscope.pendingToolCalls.clear();
        agentscope.pendingEndpointCode = null;
        agentscope.markAnswered(agentscope.pendingConfirmPrompt, decision.approved());
        // 这张卡已经答复过了：从「当前挂起」摘掉，避免下一次拦截复用一个前端已经开始怀疑的编号；
        // 但**留一份**给紧随其后的那一轮——框架会回一个 CONFIRM_RESULT 事件，界面上那张卡要凭
        // 这个编号才认得出「说的就是我」（见 withAnsweredPrompt）。
        agentscope.setPendingConfirmPrompt(null);
    }

    /** 登记一张写操作凭据；登记不了（没装 / 落库失败）返回 {@code null}，让这一轮照旧被网关拦下。 */
    private String registerConfirm(AgentscopeSession session, ConfirmDecision decision) {
        AgentRunRequest request = session.request;
        String summary = "用户确认执行写操作：" + toolNamesOf(session.pendingToolCalls);
        try {
            return confirmRegistrar.register(
                    request.userId(), session.sessionId(), decision.confirmId(), summary, session.pendingEndpointCode);
        } catch (RuntimeException e) {
            log.warn("登记写操作确认凭据失败（这一轮的写调用会被网关拦下）：userId={}", request.userId(), e);
            return null;
        }
    }

    private static String toolNamesOf(List<ToolUseBlock> toolCalls) {
        return toolCalls.stream()
                .map(AgentscopeRuntimeAdapter::nameOf)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .reduce((left, right) -> left + "、" + right)
                .orElse("（未识别）");
    }

    private static String nameOf(ToolUseBlock toolCall) {
        try {
            return toolCall.getName();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 停止这一轮：**必须带上会话身份**再喊停。
     *
     * <p>框架有两个 interrupt 重载，差别很关键：无参的那个（已标 {@code @Deprecated}）打的是
     * 「默认槽位」{@code (null, defaultSessionId)}，而平台的每一轮都跑在自己的
     * {@code (userId, sessionId)} 槽位上——打错了位置等于没停。
     *
     * <p>这不是推测，是实测出来的：一个每 100ms 吐一个词的慢模型，无参 interrupt 之后
     * 15 个词一个不少地产出完（那一轮从头跑到底）；换成带身份的 interrupt，
     * 下一处检查点就会抛 {@code InterruptedException}，这一轮当场结束。
     *
     * <p>为什么会这样：框架的打断标记挂在**会话状态**上（{@code AgentState.interruptControl()}），
     * 每一轮的循环走到检查点时读的是本会话那一份；喊在别的槽位上，本会话什么都看不到。
     */
    @Override
    public void cancel(AgentSession session, String reason) {
        AgentscopeSession agentscope = (AgentscopeSession) session;
        var analysis = agentscope.analysis;
        if (analysis != null) analysis.close();
        agentscope.agent.interrupt(agentscope.request.userId(), session.sessionId());
    }

    @Override
    public Snapshot snapshot(AgentSession session) {
        AgentscopeSession agentscope = (AgentscopeSession) session;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("agentId", agentscope.agent.getAgentId());
        payload.put("maxIters", agentscope.agent.getMaxIters());
        payload.put("stateStore", stateStore.getClass().getName());
        if (agentscope.pendingConfirmPrompt != null && !agentscope.pendingToolCalls.isEmpty()) {
            ConfirmPrompt prompt = agentscope.pendingConfirmPrompt;
            payload.put("confirmPrompt", Map.of("id", prompt.confirmId(), "action", prompt.action(), "summary", prompt.summary()));
            payload.put("confirmEndpointCode", agentscope.pendingEndpointCode);
            if (analysisFile(agentscope.pendingToolCalls.getFirst().getInput()) != null)
                payload.put("analysisExport", true);
            payload.put("pendingToolCalls", agentscope.pendingToolCalls.stream().map(call -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", call.getId());
                item.put("name", call.getName());
                item.put("input", call.getInput());
                item.put("content", call.getContent());
                item.put("metadata", call.getMetadata());
                item.put("state", call.getState() == null ? null : call.getState().name());
                return item;
            }).toList());
        }
        return new Snapshot(RUNTIME_ID, RUNTIME_VERSION, session.sessionId(), System.currentTimeMillis(), payload);
    }

    @Override
    public AgentSession resume(String sessionId, Snapshot snapshot, AgentRunRequest request) {
        if (snapshot != null && !RUNTIME_ID.equals(snapshot.runtimeId())) {
            throw new RuntimeMismatchException(sessionId, RUNTIME_ID, snapshot.runtimeId());
        }
        // 状态由 AgentStateStore 按 (userId, sessionId) 寻址；重建会话句柄即恢复（§19.5）。
        AgentscopeSession session = new AgentscopeSession(sessionId, agentFor(request), request);
        if (snapshot != null && snapshot.payload().containsKey("confirmPrompt")) {
            restoreConfirmation(session, snapshot);
        }
        return session;
    }

    @SuppressWarnings("unchecked")
    // 恢复挂起的框架工具调用和确认数据，续跑时仍使用这一轮重新取得的权限。
    private static void restoreConfirmation(AgentscopeSession session, Snapshot snapshot) {
        try {
            if (!session.sessionId().equals(snapshot.sessionId())) throw new IllegalArgumentException();
            Map<String, Object> prompt = (Map<String, Object>) snapshot.payload().get("confirmPrompt");
            String id = (String) prompt.get("id");
            String action = (String) prompt.get("action");
            String summary = (String) prompt.get("summary");
            String endpoint = (String) snapshot.payload().get("confirmEndpointCode");
            if (id == null || id.isBlank() || action == null || summary == null || endpoint == null
                    || !endpoint.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) throw new IllegalArgumentException();
            List<Map<String, Object>> calls = (List<Map<String, Object>>) snapshot.payload().get("pendingToolCalls");
            if (calls == null || calls.isEmpty()) throw new IllegalArgumentException();
            for (Map<String, Object> call : calls) {
                String callId = (String) call.get("id");
                String name = (String) call.get("name");
                if (callId == null || name == null || !(call.get("input") instanceof Map<?, ?>)) throw new IllegalArgumentException();
                String state = (String) call.get("state");
                session.pendingToolCalls.add(new ToolUseBlock(callId, name, (Map<String, Object>) call.get("input"),
                        (String) call.get("content"), (Map<String, Object>) call.get("metadata"),
                        state == null ? null : io.agentscope.core.message.ToolCallState.valueOf(state)));
            }
            session.setPendingConfirmPrompt(new ConfirmPrompt(id, action, summary));
            session.pendingEndpointCode = endpoint;
        } catch (RuntimeException e) {
            throw new com.djzy.assistant.spi.InvalidConfirmationException();
        }
    }

    /**
     * 一轮结束后释放本实例为这个会话留下的缓存（DR-22）。
     *
     * <p>为什么必须显式清：共享 agent 上有几张**没有上限**的会话表（状态缓存、权限引擎缓存），
     * 它们按 {@code (userId, sessionId)} 分段。不清就等于「访问过的会话数量」决定内存占用。
     * 清掉是安全的：配了状态库时，框架**每次调用开始都会重新从库里加载**这一段状态
     * （这正是多副本能接上同一个会话的原因），本地缓存只是同一轮里的复用。
     *
     * <p>清失败只记日志：这是清理动作，不该让已经跑完的一轮变成失败。
     */
    @Override
    public void release(AgentSession session) {
        if (!(session instanceof AgentscopeSession agentscope)) {
            return;
        }
        try {
            agentscope.agent.clearStateCache(agentscope.request.userId(), session.sessionId());
        } catch (RuntimeException e) {
            log.warn("清理会话缓存失败（不影响本轮结果）：sessionId={}", session.sessionId(), e);
        }
    }

    /**
     * 会话句柄作废 = 释放缓存，**不关 agent**。
     *
     * <p>共享 agent 是多个会话共用的，谁都不能在「自己这一轮结束」时把它关掉——
     * 关掉就等于把别人的下一轮一起杀了。真正的关闭只发生在淘汰 / 停机（{@link SharedAgentPool}）。
     */
    @Override
    public void close(AgentSession session) {
        release(session);
    }

    /** 应用停机：把池子里剩下的 agent 全部关掉（框架静态注册表不留东西）。 */
    public void closeAll() {
        agents.closeAll();
    }

    /**
     * 记下框架拦下来的待确认调用（§19.9）。
     *
     * <p>为什么不在这里自己判断「哪些是写操作」：**框架才是拦截者**，它已经算好了这一批被拦下的
     * 调用（状态 {@code ASKING}）；平台再猜一遍只会猜出第二套口径，两套口径迟早对不上。
     *
     * <p>为什么要去重：同一批待确认调用可能因为重连 / 重放被重复推来，重复记下会让用户点一次确认
     * 却提交了两条对同一次调用的答案（框架侧直接判非法）。
     */
    private void rememberPendingConfirmation(AgentscopeSession session, io.agentscope.core.event.AgentEvent event,
            com.djzy.assistant.spi.tool.AnalysisScope scope) {
        if (!(event instanceof RequireUserConfirmEvent confirm)) {
            return;
        }
        List<ToolUseBlock> calls = confirm.getToolCalls();
        if (calls == null || calls.isEmpty()) {
            return;
        }
        Set<String> known = session.pendingToolCalls.stream()
                .map(ToolUseBlock::getId)
                .filter(java.util.Objects::nonNull)
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
        List<ToolUseBlock> fresh = calls.stream()
                .filter(call -> call.getId() == null || !known.contains(call.getId()))
                .toList();
        if (!fresh.isEmpty()) {
            registerPendingToolCalls(session, fresh);
            String ref = analysisFile(fresh.getFirst().getInput());
            if (ref != null) scope.pending(ref, session.pendingConfirmPrompt.confirmId());
        }
    }

    private static String analysisFile(Map<String, Object> input) {
        return "doctor.export.upload".equals(input.get("endpointCode"))
                && input.get("args") instanceof Map<?, ?> args && args.get("sandbox_path") instanceof String ref
                && ref.startsWith(com.djzy.assistant.spi.tool.AnalysisScope.FILE_PREFIX) ? ref : null;
    }

    /**
     * 造一张确认卡的抬头（§12.2 的 {@code confirmId / action / summary}）。
     *
     * <p>为什么平台必须自己造：框架的 {@code REQUIRE_USER_CONFIRM} 只说「这几次调用要用户点头」，
     * 它没有、也不该有平台这张卡片的编号。翻译器只搬框架字段，于是事件到了前端长成
     * {@code {"confirmId":"","action":"","summary":""}}——前端回传空编号，接口一律 400，
     * 用户看到的就是「点了确认没反应」（2026-09-27 实测）。
     */
    private static ConfirmPrompt confirmPromptFor(List<ToolUseBlock> toolCalls) {
        List<String> names = toolCalls.stream()
                .map(ToolUseBlock::getName)
                .filter(java.util.Objects::nonNull)
                .distinct()
                .toList();
        String action = names.isEmpty() ? "write" : String.join(",", names);
        String summary = names.isEmpty()
                ? "即将执行一次写操作，需要您确认后才会真正执行"
                : "即将执行写操作：" + String.join("、", names) + "；确认后才会真正执行";
        try {
            String params = TOOL_KEY_MAPPER.writeValueAsString(confirmPreview(toolCalls.get(0).getInput(), 0));
            if (params.length() > 600) params = params.substring(0, 600) + "…";
            summary += "；参数：" + params;
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException("确认参数无法展示", e);
        }
        return new ConfirmPrompt(UUID.randomUUID().toString(), action, summary);
    }

    private static Object confirmPreview(Object value, int depth) {
        if (depth > 4) return "…";
        if (value instanceof String text) return text.length() > 200 ? text.substring(0, 200) + "…" : text;
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (var entry : map.entrySet()) {
                if (result.size() >= 20) { result.put("…", "…"); break; }
                String key = String.valueOf(entry.getKey());
                result.put(key, key.equals("content_base64") ? "（文件内容）" : confirmPreview(entry.getValue(), depth + 1));
            }
            return result;
        }
        if (value instanceof List<?> list) return list.stream().limit(20).map(item -> confirmPreview(item, depth + 1)).toList();
        return value;
    }

    /**
     * 给「等待确认」事件补上平台那张卡的抬头。
     *
     * <p>挂起的那张卡是**一轮一张**：一轮里出现第二次写调用会再拦一次、再造一张，与
     * 「写操作每轮 ≤3 次、凭据一次性」（§19.9）一致。
     */
    private static AgentEvent withConfirmPrompt(AgentscopeSession session, AgentEvent event) {
        if (event.type() == AgentEventType.CONFIRM_RESULT) {
            return withAnsweredPrompt(session, event);
        }
        ConfirmPrompt prompt = session.pendingConfirmPrompt;
        if (event.type() != AgentEventType.AWAITING_CONFIRM || prompt == null) {
            return event;
        }
        Map<String, Object> payload = new LinkedHashMap<>(event.payload());
        payload.put("confirmId", prompt.confirmId());
        payload.put("action", prompt.action());
        payload.put("summary", prompt.summary());
        return copyWithPayload(event, payload);
    }

    /**
     * 给「确认结果」事件补上**被答复那张卡**的编号与结论。
     *
     * <p>框架的 {@code USER_CONFIRM_RESULT} 只说「有人答复了」，它既不知道平台那张卡的编号，
     * 也不带批准/拒绝。照搬字段的结果就是事件长成
     * {@code {"confirmId":"","approved":false}}：前端拿着空编号对不回任何一张卡，
     * 也无法把卡片标成「已批准 / 已拒绝」——只能再弹一张新卡，用户就被要求确认第二次
     * （2026-09-27 实测：客户端照着流里的第一张卡去确认，拿到的是空编号，接口一律 400）。
     */
    private static AgentEvent withAnsweredPrompt(AgentscopeSession session, AgentEvent event) {
        ConfirmPrompt answered = session.answeredPrompt;
        if (answered == null) {
            return event;
        }
        Map<String, Object> payload = new LinkedHashMap<>(event.payload());
        payload.put("confirmId", answered.confirmId());
        payload.put("approved", session.answeredApproved);
        payload.put("action", answered.action());
        return copyWithPayload(event, payload);
    }

    /** 事件只换载荷：编号 / 轮次 / 序号 / 来源一律照旧，回放与落库的定位不能因为补字段而变。 */
    private static AgentEvent copyWithPayload(AgentEvent event, Map<String, Object> payload) {
        return new AgentEvent(
                event.eventId(),
                event.type(),
                event.sessionId(),
                event.turnId(),
                event.traceId(),
                event.seq(),
                event.timestampEpochMs(),
                event.source(),
                payload);
    }

    /** 记录待确认项，并暂存框架确认结果（§19.9 的 HITL 通道）。 */
    void registerPendingToolCalls(AgentSession session, List<ToolUseBlock> toolCalls) {
        AgentscopeSession target = (AgentscopeSession) session;
        if (!target.pendingToolCalls.isEmpty() || toolCalls.size() != 1) {
            throw new IllegalArgumentException("一次只允许确认一项写操作");
        }
        ToolUseBlock call = toolCalls.get(0);
        var tool = target.request.tools().find(call.getName()).orElseThrow(() -> new IllegalArgumentException("工具不存在"));
        Object selected = call.getInput().get("endpointCode");
        if (!EndpointToolPolicy.TOOL_NAME.equals(tool.name())
                || !EndpointToolPolicy.requiresConfirmation(tool.tags(), selected).orElse(false)) {
            throw new IllegalArgumentException("接口不需要确认或不可用");
        }
        ConfirmPrompt prompt = confirmPromptFor(toolCalls);
        target.pendingToolCalls.addAll(toolCalls);
        target.pendingEndpointCode = (String) selected;
        target.setPendingConfirmPrompt(prompt);
    }

    /**
     * 一张确认卡的抬头（§12.2）：{@code confirmId} 让前端能把它原样回传，{@code action / summary}
     * 是给用户看的那一行字。编号由**平台**发，框架不参与——它只负责说「这里要停一下」。
     */
    private record ConfirmPrompt(String confirmId, String action, String summary) {}

    static final class AgentscopeSession implements AgentSession {
        private volatile AnalysisMessages analysis;
        private final String sessionId;
        // 包内可见：契约测试要断言「装出来的 agent 长什么样」（AgentscopeRuntimeBaselineTest）。
        final HarnessAgent agent;
        private final AgentRunRequest request;
        private final List<ToolUseBlock> pendingToolCalls = new ArrayList<>();
        private final List<ConfirmResult> pendingConfirmResults = new ArrayList<>();
        /** 用户批准后登记的一次性凭据：**只给紧随其后的那一轮**用（取一次就清）。 */
        private String confirmIdForTurn;
        /** 当前挂起的那张确认卡（§12.2）；用户答复后清掉——一张卡只对一次拦截负责。 */
        private ConfirmPrompt pendingConfirmPrompt;
        private String pendingEndpointCode;

        /** 刚答复过的那张卡（编号 + 结论）；仅用于给紧随其后的 CONFIRM_RESULT 事件补编号。 */
        private ConfirmPrompt answeredPrompt;

        private boolean answeredApproved;

        void setPendingConfirmPrompt(ConfirmPrompt prompt) {
            this.pendingConfirmPrompt = prompt;
            if (prompt != null) {
                // 新卡一立，上一张的答复痕迹就没用了：留着会让后面的 CONFIRM_RESULT 认错卡。
                this.answeredPrompt = null;
            }
        }

        /** 记下「刚答复的是哪张卡、结论是什么」，供 {@link #withAnsweredPrompt} 使用。 */
        void markAnswered(ConfirmPrompt prompt, boolean approved) {
            this.answeredPrompt = prompt;
            this.answeredApproved = approved;
        }

        void setConfirmIdForTurn(String confirmId) {
            this.confirmIdForTurn = confirmId;
        }

        String takeConfirmIdForTurn() {
            String taken = confirmIdForTurn;
            confirmIdForTurn = null;
            return taken;
        }

        AgentscopeSession(String sessionId, HarnessAgent agent, AgentRunRequest request) {
            this.sessionId = sessionId;
            this.agent = agent;
            this.request = request;
        }

        @Override
        public String sessionId() {
            return sessionId;
        }

        @Override
        public String runtimeId() {
            return RUNTIME_ID;
        }

        @Override
        public String runtimeVersion() {
            return RUNTIME_VERSION;
        }
    }

    static Optional<String> emptyIfNull(String value) {
        return Optional.ofNullable(value);
    }
}
