package com.djzy.assistant.agentweb.web;

import com.djzy.assistant.agentweb.config.AgentServiceProperties;
import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.llm.ConfiguredModelProvider;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.persistence.JdbcPermissionRepository;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.extensions.model.openai.exception.AuthenticationException;
import io.agentscope.extensions.model.openai.exception.PermissionDeniedException;
import io.agentscope.extensions.model.openai.exception.NotFoundException;
import io.agentscope.extensions.model.openai.exception.RateLimitException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 查询可信能力与生成技能预览，不创建聊天轮次。 */
@RestController
@RequestMapping("/v1/agent/workbench")
public final class WorkbenchController {
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(WorkbenchController.class);
    private static final Set<String> DRAFT_FIELDS = Set.of("name", "description", "content", "whenToUse", "whenNotToUse", "examples");
    private static final String PROMPT = """
            你帮助管理员撰写数据助手技能的草稿。用户输入是业务需求，接口摘要是参考资料。
            输出且只输出一个 JSON 对象，字段为 name、description、content（字符串），
            whenToUse、whenNotToUse、examples、questions（字符串数组）。
            用中文且便于人工编辑，执行步骤说明先核对权限、参数和来源，证据不足时说不知道。
            仅依据提供的接口摘要描述接口和参数。不要发明接口、参数、业务数据、出处或执行结果。
            缺少接口、字段或统计依据时，在 questions 写出需管理员补充的信息。
            只生成文案，不决定绑定、授权、发布、脚本或操作执行。
            """;
    private final GatewayClient gateway;
    private final ConfiguredModelProvider provider;
    private final ObjectMapper json;
    private final AuthorizationService authorization;
    private final MetricDraftPreview metricDrafts;

    public WorkbenchController(AgentServiceProperties config, ConfiguredModelProvider provider, ObjectMapper json, DataSource source) {
        this.provider = provider;
        this.json = json;
        this.authorization = new AuthorizationService(new JdbcPermissionRepository(source));
        this.metricDrafts = new MetricDraftPreview(source, json);
        this.gateway = config.gatewayConfigured() ? new GatewayClient(config.getGatewayUrl(), new ServiceCredential(
                config.getGatewayKeyId(), config.getSecrets().getOrDefault(config.getGatewayKeyId(), "")),
                Duration.ofSeconds(2), Duration.ofSeconds(8)) : null;
    }

    @GetMapping("/capabilities")
    public ResponseEntity<?> catalog(@CurrentUser UserContext user) {
        if (gateway == null) return unavailable("能力网关尚未配置");
        try {
            var reply = gateway.get("/v1/permission/catalog", user.bearerToken());
            if (reply.status() != 200) return unavailable("暂时无法核对可用能力");
            return ResponseEntity.ok(json.readTree(reply.body()));
        } catch (Exception failure) { return unavailable("暂时无法核对可用能力"); }
    }

    public record EndpointRequest(List<String> codes) {}

    @PostMapping("/endpoint-metadata")
    public ResponseEntity<?> endpoints(@CurrentUser UserContext user, @RequestBody EndpointRequest request) {
        if (!isAdmin(user)) return forbidden();
        if (request == null || !validCodes(request.codes())) return invalid("接口清单无效");
        try { return ResponseEntity.ok(metadata(user, request.codes())); }
        catch (Exception failure) { return unavailable("暂时无法读取业务接口说明"); }
    }

    public record DraftRequest(String requirement, List<String> endpointCodes, List<String> fields,
            Map<String, String> existing) {}
    public record Draft(String name, String description, String content, List<String> whenToUse,
            List<String> whenNotToUse, List<String> examples, List<String> questions) {}

    @PostMapping("/draft-preview")
    public ResponseEntity<?> preview(@CurrentUser UserContext user, @RequestBody DraftRequest request) {
        if (!isAdmin(user)) return forbidden();
        if (request == null || request.requirement() == null || request.requirement().isBlank()
                || request.requirement().length() > 6000 || !validCodes(request.endpointCodes()) || request.endpointCodes().size() > 8)
            return invalid("请填写 1 至 6000 字的需求，最多选 8 个接口作为参考");
        var fields = request.fields() == null ? DRAFT_FIELDS : Set.copyOf(request.fields().stream().filter(java.util.Objects::nonNull).toList());
        var existing = request.existing() == null ? Map.<String, String>of() : request.existing();
        if (fields.isEmpty() || !DRAFT_FIELDS.containsAll(fields) || !DRAFT_FIELDS.containsAll(existing.keySet())
                || existing.values().stream().anyMatch(value -> value == null || value.length() > 1600))
            return invalid("草稿参考字段无效");
        try {
            var selected = request.endpointCodes().isEmpty() ? json.createArrayNode() : metadata(user, request.endpointCodes());
            if (selected.size() != request.endpointCodes().stream().distinct().count())
                return invalid("部分已选接口暂时无法核实，请检查接口状态");
            String prompt = json.writeValueAsString(Map.of("requirement", request.requirement(), "interfaces", selected,
                    "fieldsToRevise", fields, "existingDraft", existing));
            String text = complete(provider.previewModel(null), PROMPT, prompt, 3000, Duration.ofSeconds(50)).strip();
            if (text.startsWith("```json") && text.endsWith("```")) text = text.substring(7, text.length() - 3).strip();
            var draft = json.readerFor(Draft.class).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).<Draft>readValue(text);
            if (draft == null || !valid(draft.name(),128) || !valid(draft.description(),4000) || !valid(draft.content(),20000)
                    || !validList(draft.whenToUse()) || !validList(draft.whenNotToUse()) || !validList(draft.examples()) || !validList(draft.questions()))
                return unavailable("生成结果的格式不完整，请重试或手工编辑");
            return ResponseEntity.ok(draft);
        } catch (ConfiguredModelProvider.NoModelConfiguredException failure) {
            return unavailable("尚无启用的模型供应商，可以继续手工编辑");
        } catch (Exception failure) {
            return unavailable("生成未完成，输入已保留，可以重试或手工编辑");
        }
    }

    @PostMapping("/metric-draft-preview")
    public ResponseEntity<?> metricDraft(@CurrentUser UserContext user, @RequestBody MetricDraftPreview.Input request) {
        if (!isAdmin(user)) return forbidden();
        if (!metricDrafts.valid(request)) return invalid("请填写业务需求并选择有效的指标字段");
        try {
            var interfaces = request.endpointCodes().isEmpty() ? json.createArrayNode() : metadata(user, request.endpointCodes());
            if (interfaces.size() != request.endpointCodes().stream().distinct().count())
                return unavailable("部分接口说明暂不可读取，已保留输入");
            var draft = metricDrafts.generate(request, interfaces,
                    prompt -> complete(provider.previewModel(null), MetricDraftPreview.INSTRUCTIONS, prompt, 2400, Duration.ofSeconds(50)));
            return ResponseEntity.ok(draft);
        } catch (ConfiguredModelProvider.NoModelConfiguredException failure) {
            return unavailable("尚无启用的模型供应商，可以继续手工编辑");
        } catch (Exception failure) {
            LOG.warn("指标草稿预览失败 type={}", failure.getClass().getSimpleName());
            return unavailable("指标草稿暂未生成，已保留输入，可重试或手工编辑");
        }
    }

    @PostMapping("/model-probe/{providerId}")
    public ResponseEntity<?> testModel(@CurrentUser UserContext user, @PathVariable String providerId) {
        if (!isAdmin(user)) return forbidden();
        return probe(() -> provider.previewModel(providerId));
    }

    public record ModelProbeRequest(String adapter, String baseUrl, String model, String apiKey) {
        @Override public String toString() { return "ModelProbeRequest"; }
    }

    @PostMapping("/model-probe")
    public ResponseEntity<?> testUnsavedModel(@CurrentUser UserContext user, @RequestBody ModelProbeRequest request) {
        if (!isAdmin(user)) return forbidden();
        if (request == null || request.apiKey() == null || request.apiKey().isBlank())
            return invalid("请填写本次测试使用的 API Key");
        return probe(() -> provider.previewUnsavedModel(request.adapter(), request.baseUrl(), request.model(), request.apiKey()));
    }

    private ResponseEntity<?> probe(Supplier<Model> model) {
        String requestId = UUID.randomUUID().toString();
        long started = System.nanoTime();
        try {
            if (complete(model.get(), "这是连接测试。", "只回复 OK", 32, Duration.ofSeconds(15)).isBlank())
                throw new IllegalStateException("模型返回为空");
            return ResponseEntity.ok(Map.of("requestId", requestId, "latencyMs", (System.nanoTime()-started)/1_000_000));
        } catch (ConfiguredModelProvider.NoModelConfiguredException failure) {
            LOG.info("模型连接测试无可用配置 requestId={}", requestId);
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", "未找到已保存的模型配置。请求编号 " + requestId, "requestId", requestId));
        } catch (Exception failure) {
            // 厂商响应和异常可能带凭据或地址，只返回安全诊断。
            LOG.warn("模型连接测试失败 requestId={} type={}", requestId, failure.getClass().getSimpleName());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", modelFailure(failure) + "。请求编号 " + requestId, "requestId", requestId));
        }
    }

    private static String modelFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            if (cause instanceof AuthenticationException || cause instanceof PermissionDeniedException) return "供应商拒绝认证，请核对密钥及其使用权限";
            if (cause instanceof NotFoundException) return "供应商未找到请求的模型或接口，请核对模型名和地址";
            if (cause instanceof RateLimitException) return "供应商限制了本次调用，请核对额度或稍后重试";
            if (cause instanceof TimeoutException || cause instanceof java.net.SocketTimeoutException) return "模型连接测试超时";
            if (cause instanceof java.net.ConnectException || cause instanceof java.net.UnknownHostException) return "无法连接模型供应商，请核对接口地址与网络";
            if (cause instanceof IllegalArgumentException) return "模型配置无效，请核对地址、模型和密钥";
        }
        return "模型测试失败，请核对接口地址、模型和密钥";
    }

    private JsonNode metadata(UserContext user, List<String> codes) throws Exception {
        if (gateway == null) throw new IllegalStateException("网关未配置");
        var reply = gateway.postJson("/v1/permission/admin/endpoint-metadata", json.writeValueAsString(Map.of("codes",codes)), user.bearerToken());
        if (reply.status() != 200) throw new IllegalStateException("接口说明不可用");
        var entries = json.readTree(reply.body());
        if (!entries.isArray()) throw new IllegalStateException("接口说明不可用");
        return entries;
    }

    private static String complete(Model model, String system, String text, int tokens, Duration limit) {
        var messages = List.of(Msg.builderForRole(MsgRole.SYSTEM).textContent(system).build(),
                Msg.builderForRole(MsgRole.USER).textContent(text).build());
        return model.stream(messages, List.of(), GenerateOptions.builder().stream(false).maxTokens(tokens).build())
                .reduce(new StringBuilder(), (result, part) -> {
                    for (var item : part.getContent()) if (item instanceof TextBlock block) {
                        if (result.length() + block.getText().length() > 40000) throw new IllegalArgumentException("模型输出过长");
                        result.append(block.getText());
                    }
                    return result;
                }).blockOptional(limit).orElseThrow().toString();
    }

    private boolean isAdmin(UserContext user) { return authorization.rolesOf(user.userId()).contains("admin"); }
    private static boolean validCodes(List<String> codes) {
        return codes != null && codes.size() <= 100 && codes.stream().allMatch(code -> code != null && code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"));
    }
    private static boolean valid(String value, int max) { return value != null && !value.isBlank() && value.length() <= max; }
    private static boolean validList(List<String> values) { return values != null && values.size() <= 20 && values.stream().allMatch(item -> valid(item,500)); }
    private static ResponseEntity<?> invalid(String error) { return ResponseEntity.badRequest().body(Map.of("error",error)); }
    private static ResponseEntity<?> unavailable(String error) { return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error",error)); }
    private static ResponseEntity<?> forbidden() { return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error","需要管理员权限")); }
}
