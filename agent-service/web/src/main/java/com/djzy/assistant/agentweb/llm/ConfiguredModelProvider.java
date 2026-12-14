package com.djzy.assistant.agentweb.llm;

import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.llm.LlmAdapter;
import com.djzy.assistant.common.llm.LlmProviderConfig;
import com.djzy.assistant.common.persistence.JdbcLlmProviderStore;
import com.djzy.assistant.runtime.agentscope.ModelProvider;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.RuntimeMisconfiguredException;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ModelCreationContext;
import io.agentscope.core.model.ModelRegistry;
import io.agentscope.core.model.transport.HttpTransport;
import io.agentscope.core.model.transport.JdkHttpTransport;
import io.agentscope.extensions.model.openai.OpenAIChatModel;
import java.util.function.BooleanSupplier;

/**
 * 按库里的生效配置构造模型客户端（ADR-14：OpenAI 兼容协议，默认 DeepSeek）。
 *
 * <p>三个刻意的设计选择：
 *
 * <ol>
 *   <li><b>每轮直查，不缓存</b>：管理端一启用新供应商，下一轮就生效。
 *       这跟 §7 里 M2「改动立即生效」是同一条口径——配置读取的代价远小于一次模型调用。
 *   <li><b>没有生效配置就抛，不回退</b>：绝不「找不到就用环境变量里的模型」，
 *       那种兜底会让「没配」和「配错了」长得一模一样。失败信息直接说明去哪儿配。
 *   <li><b>明文 Key 只在本方法内短暂存在</b>：交给 ModelCreationContext 之后就不再被引用，
 *       不进日志、不进异常消息、不进模型上下文（§20.1.6 硬约束第 7 条）。
 * </ol>
 */
public final class ConfiguredModelProvider implements ModelProvider {

    /** 请求属性名：本轮是否要模型返回推理原文（§20.6 的「推理原文」档）。 */
    public static final String ATTR_ENABLE_THINKING = "enableThinking";

    private final JdbcLlmProviderStore store;
    private final BooleanSupplier defaultEnableThinking;
    // 2.1 默认 HTTP/2 探活需要较新的 Reactor Netty。保留 SDK 的超时设置，流式与非流式共用一个 JDK 客户端。
    private final JdkHttpTransport transport = JdkHttpTransport.builder()
            .config(OpenAIChatModel.httpTransportDefaults().build()).build();

    @jakarta.annotation.PreDestroy
    public void close() { transport.close(); }

    public ConfiguredModelProvider(JdbcLlmProviderStore store, BooleanSupplier defaultEnableThinking) {
        this.store = store;
        this.defaultEnableThinking = defaultEnableThinking;
    }

    @Override
    public Model modelFor(AgentRunRequest request) {
        LlmProviderConfig config = store.findEnabled().orElseThrow(NoModelConfiguredException::new);
        return build(config, true, wantsReasoning(request));
    }

    public Model previewModel(String providerId) {
        var config = (providerId == null ? store.findEnabled() : store.findForConnectionTest(providerId))
                .orElseThrow(NoModelConfiguredException::new);
        return build(config, false, false);
    }

    public Model previewUnsavedModel(String adapter, String baseUrl, String model, String key) {
        if (key == null) throw new IllegalArgumentException("请填写临时连接的 API Key");
        var config = new LlmProviderConfig("preview", adapter, baseUrl, model, key, null, false).normalizedConnection();
        return build(config, false, false);
    }

    private record Window(String key, int size) {}
    private volatile Window window;

    /** 同一模型配置只解析一次上下文窗口。读取 SDK 元数据不向模型发起推理请求。 */
    public int contextWindow() {
        var config = store.findEnabled().orElseThrow(NoModelConfiguredException::new);
        var cached = window;
        var key = key(config, false);
        if (cached != null && cached.key().equals(key)) return cached.size();
        window = new Window(key, contextWindow(build(config, false, false)));
        return window.size();
    }

    /** 后台整理使用即将实际推理的模型计算窗口，避免在两次读取配置之间换了供应商。 */
    public static int contextWindow(Model model) {
        int size = model.getContextWindowSize();
        return size > 0 ? size : 8192;
    }

    private Model build(LlmProviderConfig config, boolean streaming, boolean thinking) {
        LlmAdapter adapter = LlmAdapter.byId(config.adapter())
                .orElseThrow(() -> new IllegalStateException(
                        "生效的供应商 " + config.providerId() + " 使用了当前版本不认识的适配器：" + config.adapter()));

        ModelCreationContext context = ModelCreationContext.builder()
                .component(HttpTransport.class, transport)
                .apiKey(config.apiKey())
                .baseUrl(config.baseUrl())
                .stream(streaming)
                .enableThinking(thinking)
                .build();
        return ModelRegistry.resolve(adapter.modelRef(config.model()), context);
    }

    /**
     * 共享 agent 的缓存键里那一截「模型的身份」（T1-06）。
     *
     * <p>拼的是**决定模型行为的全部配置**：供应商 id、适配器、模型名、以及「要不要推理原文」。
     * 少了任何一项，都会出现「管理端换了模型，共享 agent 还在用旧的」——因为键没变，
     * 框架就把旧的 agent 交给了这一轮。密钥与地址不进键：它们变了应该重启/重建，
     * 而把密文拼进内存里的键也没有任何好处。
     */
    @Override
    public String modelKeyFor(AgentRunRequest request) {
        LlmProviderConfig config = store.findEnabled().orElseThrow(NoModelConfiguredException::new);
        return key(config, wantsReasoning(request));
    }

    @Override
    public Prepared prepare(AgentRunRequest request) {
        LlmProviderConfig config = store.findEnabled().orElseThrow(NoModelConfiguredException::new);
        boolean thinking = wantsReasoning(request);
        return new Prepared(key(config, thinking), () -> build(config, true, thinking));
    }

    private static String key(LlmProviderConfig config, boolean thinking) {
        return config.providerId() + '/' + config.adapter() + '/' + config.model() + "/thinking="
                + thinking + "/revision=" + config.updatedAt();
    }

    /** 逐轮取请求属性，缺省回退到平台级设置（个人设置项落地前，先由全局配置兜着）。 */
    private boolean wantsReasoning(AgentRunRequest request) {
        Object attribute = request == null ? null : request.attributes().get(ATTR_ENABLE_THINKING);
        if (attribute instanceof Boolean flag) {
            return flag;
        }
        return defaultEnableThinking.getAsBoolean();
    }

    /** 没有任何生效配置——这是**合法状态**（平台可以只有 noop 运行时），但没法回答需要模型的问题。 */
    public static final class NoModelConfiguredException extends RuntimeMisconfiguredException {

        NoModelConfiguredException() {
            super(UnifiedErrors.LLM_NOT_CONFIGURED);
        }
    }
}
