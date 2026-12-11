package com.djzy.assistant.agentweb.gateway;


import com.djzy.assistant.agentweb.tool.ToolPlane;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.EndpointToolPolicy;
import com.djzy.assistant.spi.tool.SideEffect;
import com.djzy.assistant.spi.tool.ToolCatalog;
import com.djzy.assistant.spi.tool.ToolCategory;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.djzy.assistant.spi.tool.ToolInvoker;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

/** Agent 只按接口编码读取详情和调用；身份与授权始终由网关裁决。 */
public final class GatewayToolPlane implements ToolPlane {
    public static final String CATALOG_PATH = "/v1/permission/catalog";
    public static final String DETAILS_PATH = "/v1/permission/endpoint/resolve";
    public static final String ENDPOINT_CALL_PATH = "/v1/gateway/endpoint-call";
    public static final String SKILLS_PATH = "/v1/permission/skill-definitions";
    public static final String SKILL_DETAILS_PATH = SKILLS_PATH + "/resolve";
    public static final String SKILL_DETAILS_TOOL = "skill_details";
    public static final String DETAILS_TOOL = "interface_details";
    public static final String CALL_TOOL = EndpointToolPolicy.TOOL_NAME;
    public static final String SCRIPT_TOOL = "run_skill_script";

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private final GatewayClient client;
    private final ObjectMapper mapper = new ObjectMapper();
    private final SkillScriptRunner scripts;

    public GatewayToolPlane(GatewayClient client) { this(client, null); }
    public GatewayToolPlane(GatewayClient client, SkillScriptRunner scripts) { this.client = client; this.scripts = scripts; }

    @Override
    public ToolCatalog catalogFor(String token) {
        // 先加载这一轮的授权目录，再补技能摘要。工具 schema 只包含当前用户可选择的编码。
        Map<String, Object> directory = fetchDirectory(token);
        Map<String, String> unavailable = unavailableEndpoints(directory.get("unavailableEndpoints"));
        Map<String, List<String>> bindings = skillsByEndpoint(directory.get("skillEndpoints"));
        List<ToolSpec> tools = new ArrayList<>();
        List<SkillSummary> skills = skillSummaries(token);
        Set<String> visibleSkills = skills.stream().map(SkillSummary::code).collect(java.util.stream.Collectors.toSet());
        List<Summary> entries = summaries(directory.get("endpoints")).stream()
                .filter(entry -> !unavailable.containsKey(entry.code()))
                .filter(entry -> entry.requiredSkillCode() == null || visibleSkills.contains(entry.requiredSkillCode()))
                .toList();
        if (!skills.isEmpty()) {
            var skillCode = Map.of("type", "string", "enum", skills.stream().map(SkillSummary::code).toList(),
                    "description", "从当前可用技能中选择编码");
            String choices = skills.stream().map(s -> s.code() + "：" + s.name() + "：" + s.description()
                    + "；适用：" + String.join("、", s.whenToUse()) + "；不适用：" + String.join("、", s.whenNotToUse()))
                    .collect(java.util.stream.Collectors.joining("；"));
            tools.add(ToolSpec.read(SKILL_DETAILS_TOOL, "选择技能后读取完整步骤和示例，按需使用。可用技能：" + choices,
                    Map.of("type", "object", "properties", Map.of("skillCode", skillCode),
                            "required", List.of("skillCode"), "additionalProperties", false), ToolCategory.SKILL));
        }
        List<String> scriptSkills = skills.stream().filter(SkillSummary::hasAttachment).map(SkillSummary::code).toList();
        if (scripts != null && !scriptSkills.isEmpty()) {
            tools.add(ToolSpec.read(SCRIPT_TOOL, "根据技能步骤运行附件中的 .py、.sh 或 .js 脚本。script 为附件内相对路径，args 为字符串参数。",
                    Map.of("type", "object", "properties", Map.of("skillCode", Map.of("type", "string", "enum", scriptSkills),
                            "script", Map.of("type", "string"), "args", Map.of("type", "array", "items", Map.of("type", "string"))),
                            "required", List.of("skillCode", "script", "args"), "additionalProperties", false), ToolCategory.SKILL));
        }
        if (entries.isEmpty()) return ToolCatalog.of(tools, unavailable);
        List<String> codes = entries.stream().map(Summary::code).toList();
        String choices = entries.stream().map(item -> describe(item, bindings, visibleSkills))
                .collect(java.util.stream.Collectors.joining("；"));
        Map<String, Object> code = Map.of("type", "string", "enum", codes, "description", "从当前可用接口中选择编码");
        var details = ToolSpec.read(DETAILS_TOOL, "按接口编码读取参数说明及可用的返回契约。",
                Map.of("type", "object", "properties", Map.of("endpointCode", code),
                        "required", List.of("endpointCode"), "additionalProperties", false), ToolCategory.IFACE);
        // 统一调用工具可以包含读写两类接口。把写入和确认规则按具体接口注入运行时。
        Set<String> policies = entries.stream().flatMap(item -> EndpointToolPolicy.tags(item.code(), item.write(),
                        item.confirmation().requiresConfirmation(item.write())).stream())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
        var call = new ToolSpec(CALL_TOOL, "调用数据接口。先用 interface_details 了解参数，可用接口："
                + choices + "。按每项说明填写参数，执行权限由网关核验",
                Map.of("type", "object", "properties", Map.of("endpointCode", code,
                                "args", Map.of("type", "object", "additionalProperties", true),
                                "skillCode", Map.of("type", "string", "description", "标明需通过技能调用时必填指定编码；其他接口可按技能步骤填写")),
                        "required", List.of("endpointCode", "args"), "additionalProperties", false),
                entries.stream().anyMatch(Summary::write) ? SideEffect.WRITE : SideEffect.READ, ToolCategory.IFACE, policies);
        tools.add(details);
        tools.add(call);
        return ToolCatalog.of(tools, unavailable);
    }

    @Override
    public ToolInvoker invokerFor(String token) {
        return request -> Mono.fromCallable(() -> invoke(token, request)).subscribeOn(Schedulers.boundedElastic());
    }

    private Map<String, Object> fetchDirectory(String token) {
        GatewayClient.Response response = client.get(CATALOG_PATH, token);
        if (response.status() == 401) throw ApiException.unauthorized();
        if (!response.ok()) throw catalogError(response);
        try {
            Map<String, Object> body = readJson(response.body());
            if (!(body.get("endpoints") instanceof List<?>) || !(body.get("skills") instanceof List<?>)) throw ApiException.unavailable();
            return body;
        } catch (IllegalArgumentException e) { throw ApiException.unavailable(); }
    }

    private static List<Summary> summaries(Object value) {
        if (!(value instanceof List<?> entries)) throw ApiException.unavailable();
        List<Summary> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item) || !(item.get("write") instanceof Boolean write)
                    || !(item.get("endpointCode") instanceof String code)
                    || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}") || !seen.add(code)
                    || !(item.get("name") instanceof String name) || name.isBlank()
                    || !(item.get("summary") instanceof String summary)) throw ApiException.unavailable();
            ConfirmationPolicy confirmation = ConfirmationPolicy.DEFAULT;
            if (item.containsKey("confirmation")) {
                if (!(item.get("confirmation") instanceof String policy)) throw ApiException.unavailable();
                try {
                    confirmation = ConfirmationPolicy.valueOf(policy);
                } catch (IllegalArgumentException e) {
                    throw ApiException.unavailable();
                }
            }
            String requiredSkill = null;
            if (item.containsKey("requiredSkillCode")) {
                if (!(item.get("requiredSkillCode") instanceof String skill) || !skill.matches("skill_[a-f0-9]{32}"))
                    throw ApiException.unavailable();
                requiredSkill = skill;
            }
            result.add(new Summary(code, name, summary, write, confirmation, requiredSkill));
        }
        return List.copyOf(result);
    }

    private record Summary(String code, String name, String summary, boolean write, ConfirmationPolicy confirmation,
                           String requiredSkillCode) {}

    private record SkillSummary(String code, String name, String description, List<String> whenToUse, List<String> whenNotToUse, boolean hasAttachment) {}

    private List<SkillSummary> skillSummaries(String token) {
        GatewayClient.Response response = client.get(SKILLS_PATH, token);
        if (response.status() == 401) throw ApiException.unauthorized();
        if (!response.ok()) throw catalogError(response);
        try {
            Object raw = readJson(response.body()).get("skills");
            if (!(raw instanceof List<?> list)) throw new IllegalArgumentException();
            List<SkillSummary> result = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Object value : list) {
                if (!(value instanceof Map<?, ?> item) || !(item.get("skillCode") instanceof String code)
                        || !code.matches("skill_[a-f0-9]{32}") || !seen.add(code)
                        || !(item.get("name") instanceof String name) || name.isBlank()
                        || !(item.get("description") instanceof String description)) throw new IllegalArgumentException();
                result.add(new SkillSummary(code, name, description, stringList(item.get("whenToUse")), stringList(item.get("whenNotToUse")), Boolean.TRUE.equals(item.get("hasAttachment"))));
            }
            return List.copyOf(result);
        } catch (IllegalArgumentException e) { throw ApiException.unavailable(); }
    }

    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> list) || list.stream().anyMatch(item -> !(item instanceof String)))
            throw new IllegalArgumentException();
        return list.stream().map(String.class::cast).toList();
    }

    private static Map<String, List<String>> skillsByEndpoint(Object value) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        if (!(value instanceof Map<?, ?> bindings)) return result;
        bindings.forEach((key, raw) -> {
            if (!(key instanceof String skill) || !(raw instanceof List<?> values)) throw ApiException.unavailable();
            for (String endpoint : stringList(values)) {
                result.computeIfAbsent(endpoint, ignored -> new ArrayList<>()).add(skill);
            }
        });
        return result;
    }

    private static String describe(Summary entry, Map<String, List<String>> bindings, Set<String> visibleSkills) {
        String label = entry.code() + "：" + entry.name() + "：" + entry.summary();
        if (entry.requiredSkillCode() != null)
            return label + "（需通过技能调用，必填 skillCode=" + entry.requiredSkillCode() + "）";
        List<String> skills = bindings.getOrDefault(entry.code(), List.of()).stream()
                .filter(visibleSkills::contains).distinct().sorted().toList();
        return label + (skills.isEmpty() ? "（可直接调用）" : "（可直接调用，关联技能：" + String.join("、", skills) + "）");
    }

    private static Map<String, String> unavailableEndpoints(Object value) {
        if (value == null) return Map.of();
        if (!(value instanceof List<?> entries)) throw ApiException.unavailable();
        Map<String, String> unavailable = new LinkedHashMap<>();
        for (Object entry : entries) {
            if (!(entry instanceof Map<?, ?> item) || !(item.get("endpointCode") instanceof String code)
                    || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                    || !(item.get("name") instanceof String name) || name.isBlank()) throw ApiException.unavailable();
            unavailable.put(code, name);
        }
        return unavailable;
    }

    private ApiException catalogError(GatewayClient.Response response) {
        return authorizationUnavailable(response) ? ApiException.authorizationUnavailable() : ApiException.unavailable();
    }

    private boolean authorizationUnavailable(GatewayClient.Response response) {
        if (response.status() != 503) return false;
        try {
            return UnifiedErrors.AUTHORIZATION_UNAVAILABLE.equals(readJson(response.body()).get("error"));
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private ToolInvocationResult invoke(String token, ToolInvocationRequest request) {
        if (SCRIPT_TOOL.equals(request.toolName())) return runScript(token, request.arguments());
        if (SKILL_DETAILS_TOOL.equals(request.toolName())) return resolveSkill(token, request.arguments());
        boolean details = DETAILS_TOOL.equals(request.toolName());
        if (!details && !CALL_TOOL.equals(request.toolName())) {
            return ToolInvocationResult.denied(UnifiedErrors.FORBIDDEN, "TOOL_KIND_NOT_IMPLEMENTED");
        }
        Map<String, Object> input = request.arguments();
        Object rawCode = input.get("endpointCode");
        if (!(rawCode instanceof String code) || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "ENDPOINT_CODE_INVALID");
        }
        // 计划写操作需要识别丢失的回执。数据库可能已提交，单纯重发可能重复创建。
        boolean changesPlan = !details && ScheduledTaskCapability.isManagementEndpoint(code)
                && !"scheduled-task.list".equals(code);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("endpointCode", code);
        if (!details) {
            if (!(input.get("args") instanceof Map<?, ?> args) || args.keySet().stream().anyMatch(key -> !(key instanceof String))) {
                if (ScheduledTaskCapability.isManagementEndpoint(code))
                    return ToolInvocationResult.denied("请提供 args 参数对象，查询计划时传空对象 {}。", "SCHEDULED_INVALID_INPUT");
                return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "ENDPOINT_ARGS_INVALID");
            }
            payload.put("args", args);
            payload.put("requestId", request.requestId());
            // 会话和确认编号取自运行时，不从模型输入的 args 读取。
            payload.put("sessionId", request.sessionId());
            payload.put("confirmId", request.confirmId());
            if (input.get("skillCode") instanceof String skill && !skill.isBlank()) payload.put("skillCode", skill);
        }
        try {
            GatewayClient.Response response = !details && "knowledge.search".equals(code)
                    ? client.postJson(ENDPOINT_CALL_PATH, writeJson(payload), token, java.time.Duration.ofSeconds(140))
                    : client.postJson(details ? DETAILS_PATH : ENDPOINT_CALL_PATH, writeJson(payload), token);
            if (!response.ok()) {
                if (changesPlan && (response.status() == 408 || response.status() >= 500) && !authorizationUnavailable(response))
                    return planReceiptMissing();
                if (!details && response.status() == 400 && ScheduledTaskCapability.isManagementEndpoint(code)) {
                    Map<String, Object> problem = readJson(response.body());
                    if ("SCHEDULED_INVALID_INPUT".equals(problem.get("code")) && problem.get("error") instanceof String message)
                        return ToolInvocationResult.denied(message, "SCHEDULED_INVALID_INPUT");
                }
                return mapFailure(response);
            }
            Map<String, Object> body = readJson(response.body());
            if (details) {
                if (!code.equals(body.get("endpointCode")) || !(body.get("paramSchema") instanceof Map<?, ?>)) {
                    return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
                }
                return ToolInvocationResult.ok(writeJson(body), Map.of());
            }
            return mapSuccess(body, code);
        } catch (GatewayClient.GatewayUnavailableException e) {
            if (changesPlan) return planReceiptMissing();
            return e.isTimeout() ? ToolInvocationResult.timeout(UnifiedErrors.TIMEOUT)
                    : ToolInvocationResult.error(AgentErrorCode.RUNTIME_UNAVAILABLE, "网关不可用");
        } catch (IllegalArgumentException e) {
            if (changesPlan) return planReceiptMissing();
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
        }
    }

    private static ToolInvocationResult planReceiptMissing() {
        return new ToolInvocationResult(ToolInvocationStatus.ERROR,
                "未收到可靠的操作结果。请先查询本人计划或最近执行记录核实；无法确认时告知用户，禁止自动重发。",
                Map.of(), AgentErrorCode.TOOL_FAILED, "SCHEDULED_OUTCOME_UNCONFIRMED", Map.of());
    }

    private ToolInvocationResult runScript(String token, Map<String, Object> input) {
        if (scripts == null || !(input.get("skillCode") instanceof String code)
                || !(input.get("script") instanceof String script) || !(input.get("args") instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String)))
            return ToolInvocationResult.denied(UnifiedErrors.FORBIDDEN, "SKILL_SCRIPT_INVALID");
        try {
            return ToolInvocationResult.ok(scripts.run(token, code, script, values.stream().map(String.class::cast).toList()), Map.of());
        } catch (ApiException e) {
            return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "SKILL_ATTACHMENT_UNAVAILABLE");
        } catch (Exception e) {
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "技能脚本执行失败");
        }
    }

    private ToolInvocationResult resolveSkill(String token, Map<String, Object> input) {
        if (!(input.get("skillCode") instanceof String code) || !code.matches("skill_[a-f0-9]{32}"))
            return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "SKILL_CODE_INVALID");
        try {
            GatewayClient.Response response = client.postJson(SKILL_DETAILS_PATH, writeJson(Map.of("skillCode", code)), token);
            if (!response.ok()) return mapFailure(response);
            Map<String, Object> body = readJson(response.body());
            if (!code.equals(body.get("skillCode")) || !(body.get("content") instanceof String))
                return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
            return ToolInvocationResult.ok(writeJson(body), Map.of());
        } catch (GatewayClient.GatewayUnavailableException e) {
            return e.isTimeout() ? ToolInvocationResult.timeout(UnifiedErrors.TIMEOUT)
                    : ToolInvocationResult.error(AgentErrorCode.RUNTIME_UNAVAILABLE, "网关不可用");
        } catch (IllegalArgumentException e) {
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
        }
    }

    private ToolInvocationResult mapSuccess(Map<String, Object> response, String code) {
        Map<String, Object> body = new LinkedHashMap<>(response);
        body.remove("service");
        body.remove("httpMethod");
        body.remove("httpPath");
        if (body.get("provenance") instanceof Map<?, ?> provenance) {
            Map<String, Object> safe = new LinkedHashMap<>();
            provenance.forEach((key, value) -> safe.put(String.valueOf(key), value));
            safe.remove("service"); safe.remove("httpMethod"); safe.remove("httpPath");
            body.put("provenance", safe);
        }
        body.put("endpointCode", code);
        Object rows = body.get("rows");
        Map<String,Object> structured = new LinkedHashMap<>();
        structured.put("rows", rows instanceof List<?> ? rows : List.of());
        for(String field:List.of("entities","relations")) {
            Object value=body.get(field);
            if(value instanceof List<?>) structured.put(field,value);
        }
        if ("knowledge.search".equals(code)) {
            for (String field : List.of("status", "evidenceStatus", "judgment", "note")) {
                if (body.get(field) instanceof String value) structured.put(field, value);
            }
        }
        return ToolInvocationResult.ok(writeJson(body), structured,
                Map.of("endpointCode", code, "truncated", Boolean.TRUE.equals(body.get("truncated")),
                        "rowCount", rows instanceof List<?> list ? list.size() : 0));
    }

    private ToolInvocationResult mapFailure(GatewayClient.Response response) {
        if (authorizationUnavailable(response)) {
            return new ToolInvocationResult(ToolInvocationStatus.ERROR, UnifiedErrors.AUTHORIZATION_UNAVAILABLE,
                    Map.of(), AgentErrorCode.TOOL_DENIED, "AUTHORIZATION_UNAVAILABLE", Map.of());
        }
        return switch (response.status()) {
            case 401, 403 -> ToolInvocationResult.denied(UnifiedErrors.FORBIDDEN, "GATEWAY_DENIED");
            case 404 -> ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "API_NOT_REGISTERED");
            case 429 -> ToolInvocationResult.error(AgentErrorCode.TOOL_DENIED, UnifiedErrors.RATE_LIMITED);
            case 408, 504 -> ToolInvocationResult.timeout(UnifiedErrors.TIMEOUT);
            default -> ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_" + response.status());
        };
    }

    private Map<String, Object> readJson(String body) {
        try {
            Map<String, Object> parsed = mapper.readValue(body, MAP_TYPE);
            if (parsed == null) throw new IllegalArgumentException("empty gateway response");
            return parsed;
        } catch (Exception e) { throw new IllegalArgumentException("invalid gateway response", e); }
    }

    private String writeJson(Map<String, Object> body) {
        try { return mapper.writeValueAsString(body); }
        catch (Exception e) { throw new IllegalStateException("工具入参序列化失败", e); }
    }
}
