package com.djzy.assistant.runtime.agentscope;

import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvoker;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.djzy.assistant.spi.tool.EndpointToolPolicy;
import com.djzy.assistant.spi.tool.AnalysisScope;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Mono;

/**
 * 框架工具 → 平台 {@code ToolInvoker} 的桥（ADR-32 ③ / §18.11.3）。
 *
 * <p>这是「运行时不得自行执行工具」的落点：框架侧只看到工具 schema，
 * 真正执行一律回到平台管线（PRE → GUARD → EXECUTE → POST → RESULT）。
 *
 * <p>**它里面不存任何「这一次调用」的东西**（回调、请求 id、截止时间都不存）：同一个工具面
 * 的 agent 是跨用户、跨会话共享的（T1-06），工具对象在并发调用之间是同一个。
 * 这些值每次都从 {@link RuntimeContext} 的 extra 里取——框架会把发起这一轮时带进来的
 * {@code RuntimeContext} 原样交给工具，所以拿到的永远是**这一轮**的值。
 *
 * <h2>为什么继承 {@code ToolBase}（T1-12 的结论在 2026-09-27 被推翻一次）</h2>
 *
 * <p>原来这里是 legacy {@code AgentTool} 的直实现，注释里写着「框架的权限门只认 {@code ToolBase}
 * 的子类，所以框架永远不会为平台工具发确认事件，要做工具级硬拒绝得先继承 {@code ToolBase}」。
 * 那句判断本身是对的，但结论用错了地方：**写操作的用户确认正是靠这条门**。
 * 不继承的结果是实测出来的——对话里模型调 {@code POST /doctor/export/upload}，
 * 网关 G3 直接 403（审计 reason = {@code CONFIRM_REQUIRED}），平台上连一张确认卡都发不出来。
 *
 * <p>继承之后：框架在**执行之前**逐个调 {@link #checkPermissions}，写操作得到 {@code ASK}，
 * 框架据此把这次调用标成 {@code ASKING}、发 {@code REQUIRE_USER_CONFIRM} 并挂起这一轮；
 * 用户点确认，平台登记一次性凭据（§19.9），续跑那一轮把凭据带给网关。
 *
 * <p><b>这里只回答「要不要问用户」，不回答「有没有权限」</b>。权限（谁能不能调哪个接口）永远只有
 * 网关一个判定点（§4.8 节点 E / DR-21）。把两层混在一起，就等于在运行时里又造了一个权限中心。
 */
final class PlatformToolAdapter extends ToolBase {

    private static final Logger log = LoggerFactory.getLogger(PlatformToolAdapter.class);

    private static final String SANDBOX_PATH_ARG = "sandbox_path";

    private final ToolSpec spec;

    PlatformToolAdapter(ToolSpec spec) {
        // 工具定义直接来自本轮目录，具体业务入参由 interface_details 提供。
        super(
                spec.name(),
                spec.description(),
                spec.inputSchema(),
                !spec.sideEffect().isWrite(),
                // 同一轮中的多次脚本可能读写同一会话工作区，串行执行。是否需要确认仍由上面的权限策略决定。
                !"run_skill_script".equals(spec.name()) && !AnalysisScope.TOOL.equals(spec.name()),
                false,
                null,
                false,
                false);
        this.spec = spec;
    }

    /**
     * 接口调用由受信目录决定是否弹卡，其余平台工具沿用自身声明的读写策略。
     * 免确认的接口透传，权限仍由网关复核。
     */
    @Override
    public Mono<PermissionDecision> checkPermissions(
            Map<String, Object> toolInput, PermissionContextState context) {
        if (EndpointToolPolicy.TOOL_NAME.equals(spec.name())) {
            var confirm = EndpointToolPolicy.requiresConfirmation(spec.tags(),
                    toolInput == null ? null : toolInput.get("endpointCode"));
            if (confirm.isEmpty()) return Mono.just(PermissionDecision.deny("接口不可用"));
            return Mono.just(confirm.get() ? PermissionDecision.ask("确认调用接口") : PermissionDecision.passthrough(spec.name()));
        }
        if (spec.sideEffect().isWrite()
                && !(spec.category() == com.djzy.assistant.spi.tool.ToolCategory.PLATFORM
                    && spec.tags().contains(ToolSpec.PLATFORM_WRITE_WITHOUT_CONFIRMATION))) {
            return Mono.just(PermissionDecision.ask(spec.name()));
        }
        return Mono.just(PermissionDecision.passthrough(spec.name()));
    }

    // AgentScope 对自行管理超时的工具跳过默认五分钟计时。其余工具沿用 SDK 配置。
    @Override
    public boolean isTimeoutManaged() {
        return AnalysisScope.TOOL.equals(spec.name());
    }

    @Override
    public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
        RuntimeContext context = param.getRuntimeContext();
        ToolUseBlock toolUse = param.getToolUseBlock();
        Map<String, Object> attributes = context == null || context.getExtra() == null
                ? Map.of()
                : context.getExtra();
        ToolInvoker invoker =
                attributes.get(CallAttributes.TOOL_INVOKER) instanceof ToolInvoker found ? found : null;
        if (invoker == null) {
            // 正常路径到不了这里：发起这一轮时一定把 invoker 放进了 RuntimeContext。
            // 真到了这里就**一律不执行**——绕开平台管线的工具调用，等于同时绕开配额、
            // 防重放、确认闸口与审计（§18.11.3），宁可失败也不能放过去。
            log.error(
                    "工具调用缺少平台执行回调，已拒绝执行：tool={} turnId={}",
                    spec.name(),
                    attributes.get(CallAttributes.TURN_ID));
            return Mono.just(errorBlock(toolUse, "工具暂不可用，请稍后重试"));
        }
        Map<String, Object> input = param.getInput() == null ? new LinkedHashMap<>() : new LinkedHashMap<>(param.getInput());
        // 绑定框架上下文给出的身份和轮次，再调用平台工具适配器。
        boolean dynamic = isTimeoutManaged();
        var analysis = (AnalysisMessages) attributes.get(AnalysisMessages.KEY);
        if (dynamic) {
            if (analysis == null) return Mono.just(errorBlock(toolUse, "本轮无法执行动态分析"));
            input = analysis.take(idOf(toolUse));
        }
        Map<String, Object> invocationAttributes = new LinkedHashMap<>(attributes);
        if (EndpointToolPolicy.TOOL_NAME.equals(spec.name())) {
            Object endpoint = input.get("endpointCode");
            EndpointToolPolicy.isWrite(spec.tags(), endpoint)
                    .ifPresent(write -> invocationAttributes.put(EndpointToolPolicy.WRITE_CONTEXT, write));
            // 只转换目录声明的上传接口的 args，保留模型原始参数供历史和确认续跑使用。
            if (EndpointToolPolicy.allowsSandboxUpload(spec.tags(), endpoint)
                    && input.get("args") instanceof Map<?, ?> raw) {
                Map<String, Object> arguments = new LinkedHashMap<>();
                for (var entry : raw.entrySet()) {
                    if (!(entry.getKey() instanceof String key)) return Mono.just(errorBlock(toolUse, "接口参数无效"));
                    arguments.put(key, entry.getValue());
                }
                Optional<String> failure = fillContentFromSandbox(arguments, attributes);
                if (failure.isPresent()) return Mono.just(errorBlock(toolUse, failure.get()));
                input.put("args", arguments);
            }
        }
        ToolInvocationRequest invocation = new ToolInvocationRequest(
                spec.name(),
                input,
                context.getUserId(),
                context.getSessionId(),
                stringOf(attributes.get(CallAttributes.TURN_ID)),
                stringOf(attributes.get(CallAttributes.TRACE_ID)),
                stringOf(attributes.get(CallAttributes.REQUEST_ID)),
                stringOf(attributes.get(CallAttributes.CONFIRM_ID)),
                longOf(attributes.get(CallAttributes.DEADLINE_EPOCH_MS)),
                invocationAttributes);
        Mono<ToolInvocationResult> call = Mono.defer(() -> Mono.from(invoker.invoke(invocation)));
        if (dynamic) {
            call = call.timeout(AnalysisScope.TOOL_WAIT, Mono.defer(() -> {
                analysis.scope.close();
                return Mono.just(ToolInvocationResult.timeout("分析工具等待超时，未交付结果。"));
            }));
        }
        return call.map(result -> dynamic ? analysis.hold(toBlock(toolUse, result), invocation.arguments(),
                        Boolean.TRUE.equals(result.meta().get("correctable"))) : toBlock(toolUse, result))
                // 错误归一化：对外只给稳定措辞，不泄露内部堆栈与异常细节（TCK-12）。
                .onErrorResume(e -> Mono.just(errorBlock(toolUse, "工具暂不可用，请稍后重试")));
    }

    /**
     * 沙箱产物的写操作：模型只给路径，字节由**宿主代理**读出来（§18.5.3）。
     *
     * <p>提供 {@code sandbox_path} 时读取文件，将实际内容编码为 {@code content_base64}，
     * 再移除只用于定位文件的路径。
     *
     * <p>为什么必须有这条路：让模型搬运 8.5KB 的不透明字符串，实测会翻车（它打印了截断预览，
     * 再凭碎片拼出一个 224 字节的坏 xlsx）。路径是短的、可校验的，字节是不可见的长串——只让模型碰前者。
     *
     * @return 读取失败时返回原因，调用方停止上传。
     */
    private static Optional<String> fillContentFromSandbox(
            Map<String, Object> input, Map<String, Object> attributes) {
        Object path = input.get(SANDBOX_PATH_ARG);
        if (path == null) return Optional.empty();
        if (!(path instanceof String filePath) || filePath.isBlank()) return Optional.of("请提供沙箱 out 目录中的文件路径");
        // 给了路径就**以路径为准**，无视模型同时填的 content_base64：它抄长串抄错过一次
        // （2026-09-27 拼出 224 字节的坏文件），路径是短的、能对得上的那一份。
        Object reader = attributes.get(CallAttributes.SANDBOX_ARTIFACT_READER);
        if (!(reader instanceof SandboxArtifactReader sandboxReader)) {
            return Optional.of("本轮无法使用沙箱工件目录，未上传文件");
        }
        Optional<byte[]> content = sandboxReader.read(filePath);
        if (content.isEmpty()) {
            return Optional.of("无法读取该文件，请确认它已生成在当前用户的沙箱 out 目录中");
        }
        // 摘掉 sandbox_path 再发车：它是平台与模型之间的约定，不属于接口的入参。
        input.remove(SANDBOX_PATH_ARG);
        input.put("content_base64", java.util.Base64.getEncoder().encodeToString(content.get()));
        if (input.get("file_name") == null || String.valueOf(input.get("file_name")).isBlank()) {
            String name = filePath.replace('\\', '/');
            int slash = name.lastIndexOf('/');
            input.put("file_name", slash < 0 ? name : name.substring(slash + 1));
        }
        return Optional.empty();
    }

    /**
     * 工具结果 → 框架结果块。
     *
     * <p>为什么必须显式带 state：框架的默认块是「成功」。失败结果若也标成成功，
     * 工具卡会出现「状态成功、正文却是失败原因」这种自相矛盾的呈现，审计也读不准。
     * 状态只做平台侧 {@code ToolInvocationStatus} 的直译，不猜框架语义。
     */
    private static ToolResultBlock toBlock(ToolUseBlock toolUse, ToolInvocationResult result) {
        String content = result.content();
        String text = content == null || content.isBlank() ? "工具暂不可用，请稍后重试" : content;
        // 把平台拒绝、超时与执行失败转成框架可识别的工具状态，模型能据此区分结果。
        ToolResultState state = switch (result.status()) {
            case DENIED -> ToolResultState.DENIED;
            case ERROR, TIMEOUT -> ToolResultState.ERROR;
            default -> ToolResultState.SUCCESS;
        };
        return new ToolResultBlock(
                idOf(toolUse), nameOf(toolUse), List.<ContentBlock>of(TextBlock.builder().text(text).build()),
                metadata(text, result), state);
    }

    /** 失败块：id / 名字要照原样带回去，否则平台上找不到这是哪一次调用。 */
    private static ToolResultBlock errorBlock(ToolUseBlock toolUse, String message) {
        return new ToolResultBlock(
                idOf(toolUse),
                nameOf(toolUse),
                List.<ContentBlock>of(TextBlock.builder().text(message).build()),
                Map.of(),
                ToolResultState.ERROR);
    }

    /**
     * 结果块元数据。
     *
     * <p>为什么把正文和字节数塞进 metadata：框架的 {@code TOOL_RESULT_END} 事件不带结果体，
     * 而事实表要记 {@code result_size}、界面要显示「结果 N 字节」（§8.3 / §12.2）。
     * 平台侧正好知道这次返回了多少字节，从这里带出去比事后估算准。
     */
    private static Map<String, Object> metadata(String text, ToolInvocationResult result) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put("content", text);
        metadata.put("resultSize", text.getBytes(StandardCharsets.UTF_8).length);
        for (String key : List.of("endpointRequestId", "endpointCode", "endpointOutcome", "analysisArtifact")) {
            if (result.meta().get(key) instanceof String value) metadata.put(key, value);
        }
        if (result.isSuccess() && result.meta().get("analysisArtifacts") instanceof List<?> entries) {
            var artifacts = new ArrayList<Map<String, String>>();
            for (Object entry : entries) {
                if (!(entry instanceof Map<?, ?> item) || !(item.get("id") instanceof String id)
                        || !(item.get("name") instanceof String name) || !id.matches("[0-9a-f-]{36}")
                        || name.length() > 150 || artifacts.size() >= 32) throw new IllegalArgumentException();
                artifacts.add(Map.of("id", id, "name", name));
            }
            metadata.put("analysisArtifacts", List.copyOf(artifacts));
        }
        if (result.isSuccess() && result.meta().get("analysisFileFailures") instanceof List<?> entries) {
            var failures = new ArrayList<Map<String, String>>();
            for (Object entry : entries) {
                if (!(entry instanceof Map<?, ?> item) || !(item.get("name") instanceof String name)
                        || !(item.get("message") instanceof String message) || name.length() > 150
                        || message.length() > 200 || failures.size() >= 32) throw new IllegalArgumentException();
                failures.add(Map.of("name", name, "message", message));
            }
            metadata.put("analysisFileFailures", List.copyOf(failures));
        }
        if (result.isSuccess() && "knowledge.search".equals(result.meta().get("endpointCode"))) {
            var sources = new LinkedHashMap<String, String>();
            collectSources(result.data().get("rows"),sources);
            for(String field:List.of("entities","relations")) {
                if(result.data().get(field) instanceof List<?> graph) for(Object item:graph)
                    if(item instanceof Map<?,?> record) collectSources(record.get("sources"),sources);
            }
            if (!sources.isEmpty()) metadata.put("knowledgeSources", sources.entrySet().stream()
                    .map(e -> Map.of("url", e.getKey(), "name", e.getValue())).toList());
        }
        return metadata;
    }

    private static void collectSources(Object value,Map<String,String> sources) {
        if(!(value instanceof List<?> rows)) return;
        for(Object item:rows) {
            if (!(item instanceof Map<?, ?> row) || !(row.get("documentId") instanceof String id)
                    || !(row.get("fileName") instanceof String name) || !(row.get("sourceUrl") instanceof String url)) continue;
            if (id.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
                    && url.equals("/sources/" + id) && !name.isBlank()) sources.putIfAbsent(url, name);
        }
    }

    private static String idOf(ToolUseBlock toolUse) {
        return toolUse == null ? null : toolUse.getId();
    }

    private static String nameOf(ToolUseBlock toolUse) {
        return toolUse == null ? null : toolUse.getName();
    }

    private static String stringOf(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    /** 截止时间是 long：extra 里放的是 Long，缺省给 0（平台侧按「没有截止时间」处理）。 */
    private static long longOf(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }
}
