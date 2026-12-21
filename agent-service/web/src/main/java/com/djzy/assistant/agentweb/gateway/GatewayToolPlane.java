package com.djzy.assistant.agentweb.gateway;


import com.djzy.assistant.agentweb.tool.ToolPlane;
import com.djzy.assistant.agentweb.analysis.AnalysisService;
import com.djzy.assistant.spi.tool.AnalysisScope;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner;
import com.djzy.assistant.agentweb.skill.SandboxSnapshots;
import com.djzy.assistant.agentweb.gateway.SkillAttachmentReader.RevisionChanged;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.api.EndpointOutcome;
import com.djzy.assistant.common.api.EndpointCallTiming;
import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.skill.SkillScriptContract;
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
    private static final String EXPORT_UPLOAD = "doctor.export.upload";

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};
    private static final TypeReference<List<SkillScriptContract.Entry>> SCRIPT_ENTRIES = new TypeReference<>() {};
    private record ViewedScripts(long revision, Map<String, SkillScriptContract.Entry> entries) {}
    private final GatewayClient client;
    private final ObjectMapper mapper = new ObjectMapper();
    private final SkillScriptRunner scripts;
    private final SandboxSnapshots snapshots;
    private final AnalysisService analysis;

    public GatewayToolPlane(GatewayClient client) { this(client, null); }
    public GatewayToolPlane(GatewayClient client, SkillScriptRunner scripts) { this(client, scripts, null); }
    public GatewayToolPlane(GatewayClient client, SkillScriptRunner scripts, SandboxSnapshots snapshots) {
        this(client, scripts, snapshots, null);
    }
    public GatewayToolPlane(GatewayClient client, SkillScriptRunner scripts, SandboxSnapshots snapshots,
                            AnalysisService analysis) {
        this.analysis = analysis;
        this.client = client;
        this.scripts = scripts;
        this.snapshots = snapshots;
    }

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
            tools.add(ToolSpec.read(SCRIPT_TOOL, "先用 skill_details 获取本轮可执行的入口和说明。script 填该入口的相对路径，args 按技能说明填写，最多 50 个字符串，每项最多 4000 字符。结果为脚本输出文本。"
                    + (snapshots == null ? "" : "当前会话的脚本可接续使用 /workspace 中的工作文件，定时执行只在当次运行内共享。使用前先核对文件是否完整。"),
                    Map.of("type", "object", "properties", Map.of("skillCode", Map.of("type", "string", "enum", scriptSkills),
                            "script", Map.of("type", "string"), "args", Map.of("type", "array", "items", Map.of("type", "string"))),
                            "required", List.of("skillCode", "script", "args"), "additionalProperties", false), ToolCategory.SKILL));
        }
        if (entries.isEmpty()) return ToolCatalog.of(tools, unavailable);
        List<String> codes = entries.stream().map(Summary::code).toList();
        String choices = entries.stream().map(item -> describe(item, bindings, visibleSkills))
                .collect(java.util.stream.Collectors.joining("；"));
        Map<String, Object> code = Map.of("type", "string", "enum", codes, "description", "从当前可用接口中选择编码");
        var options = Map.of("type", "object", "properties", Map.of(
                "field", Map.of("type", "string", "description", "从选定接口的动态选项字段中原样填写字段名"),
                "query", Map.of("type", "string", "description", "按编码、业务名称或别名搜索；省略可浏览"),
                "cursor", Map.of("type", "string", "description", "同一字段与搜索词的上一页返回的 nextCursor")),
                "required", List.of("field"), "additionalProperties", false);
        String optionFields = entries.stream().filter(entry -> !entry.optionFields().isEmpty())
                .map(entry -> entry.code() + "：" + String.join("、", entry.optionFields()))
                .collect(java.util.stream.Collectors.joining("；"));
        String detailInstructions = optionFields.isEmpty() ? "读取选定接口的完整入参与返回契约。"
                : "读取选定接口的完整入参与返回契约。需要候选值时，首次调用即可传 options.field 和可选的 options.query，"
                    + "同时取得契约和候选。动态选项字段：" + optionFields
                    + "。搜索请传业务关键词，结合用户原话和定义选择。没有匹配项可调整关键词或分页浏览。";
        var details = ToolSpec.read(DETAILS_TOOL, detailInstructions,
                Map.of("type", "object", "properties", Map.of("endpointCode", code, "options", options),
                        "required", List.of("endpointCode"), "additionalProperties", false), ToolCategory.IFACE);
        // 只有本轮可用的导出上传写接口能使用沙箱文件。模型提供的字段名不会授予读取能力。
        Set<String> policies = entries.stream().flatMap(item -> EndpointToolPolicy.tags(item.code(), item.write(),
                        item.confirmation().requiresConfirmation(item.write()), EXPORT_UPLOAD.equals(item.code())).stream())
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
        if (analysis != null && !token.startsWith("scheduled.") && visibleSkills.contains(analysis.skill())) {
            var access = access(entries, bindings);
            if (!access.sources().isEmpty()) tools.add(analysis.spec(access));
        }
        return ToolCatalog.of(tools, unavailable);
    }

    @Override
    public ToolInvoker invokerFor(String token) {
        Map<String, String> viewedVersions = new java.util.concurrent.ConcurrentHashMap<>();
        Map<String, ViewedScripts> viewedScripts = new java.util.concurrent.ConcurrentHashMap<>();
        var turn = analysis == null ? null : analysis.new Turn();
        return request -> Mono.fromCallable(() -> {
            if (turn != null && AnalysisScope.TOOL.equals(request.toolName()) && !token.startsWith("scheduled."))
                return turn.invoke(client, token, request, viewedVersions, () -> currentAccess(token));
            return invoke(token, request, viewedVersions, viewedScripts);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    private AnalysisService.Access currentAccess(String token) {
        if (token.startsWith("scheduled.") || skillSummaries(token).stream().noneMatch(s -> s.code().equals(analysis.skill())))
            throw new SecurityException();
        var directory = fetchDirectory(token);
        var unavailable = unavailableEndpoints(directory.get("unavailableEndpoints"));
        return access(summaries(directory.get("endpoints")).stream()
                .filter(entry -> !unavailable.containsKey(entry.code())).toList(), skillsByEndpoint(directory.get("skillEndpoints")));
    }

    private AnalysisService.Access access(List<Summary> entries, Map<String, List<String>> bindings) {
        var reads = entries.stream().filter(e -> !e.write() && e.requiredSkillCode() == null
                && bindings.getOrDefault(e.code(), List.of()).contains(analysis.skill())).map(Summary::code).toList();
        boolean upload = entries.stream().anyMatch(e -> e.code().equals(EXPORT_UPLOAD) && e.write()
                && e.confirmation().requiresConfirmation(true) && e.requiredSkillCode() == null);
        return analysis.access(reads, upload);
    }

    @Override public void discardPending(String login, String session, String prompt) {
        if (analysis != null) analysis.discard(login, session, prompt);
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
            result.add(new Summary(code, name, summary, write, confirmation, requiredSkill,
                    optionalStrings(item.get("whenToUse")), optionalStrings(item.get("whenNotToUse")),
                    optionalStrings(item.get("optionFields"))));
        }
        return List.copyOf(result);
    }

    private record Summary(String code, String name, String summary, boolean write, ConfirmationPolicy confirmation,
                           String requiredSkillCode, List<String> whenToUse, List<String> whenNotToUse,
                           List<String> optionFields) {}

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

    private static List<String> optionalStrings(Object value) {
        return value == null ? List.of() : stringList(value);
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
        if (!entry.whenToUse().isEmpty()) label += " 适用：" + String.join("、", entry.whenToUse());
        if (!entry.whenNotToUse().isEmpty()) label += " 不适用：" + String.join("、", entry.whenNotToUse());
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

    private ToolInvocationResult invoke(String token, ToolInvocationRequest request, Map<String, String> viewedVersions,
                                        Map<String, ViewedScripts> viewedScripts) {
        if (SCRIPT_TOOL.equals(request.toolName())) return runScript(token, request, viewedScripts);
        if (SKILL_DETAILS_TOOL.equals(request.toolName())) return resolveSkill(token, request.arguments(), viewedScripts);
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
        boolean changesPlan = !details && ScheduledTaskCapability.writesPlan(code);
        boolean write = changesPlan || (!details && Boolean.TRUE.equals(request.attributes().get(EndpointToolPolicy.WRITE_CONTEXT)));
        // 请求编号逐笔生成。计划变更沿用这个编号查询回执。
        String callId = details ? null : (changesPlan ? "sop-" : "call-") + java.util.UUID.randomUUID();
        String operationId = changesPlan ? callId : null;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("endpointCode", code);
        if (details && input.get("options") != null) payload.put("options", input.get("options"));
        if (!details) {
            if (!(input.get("args") instanceof Map<?, ?> args) || args.keySet().stream().anyMatch(key -> !(key instanceof String))) {
                if (ScheduledTaskCapability.isManagementEndpoint(code))
                    return ToolInvocationResult.denied("请提供 args 参数对象，查询计划时传空对象 {}。", "SCHEDULED_INVALID_INPUT");
                return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "ENDPOINT_ARGS_INVALID");
            }
            if (EXPORT_UPLOAD.equals(code)) {
                // 导出服务在业务参数中登记文件归属，必须与本次调用的真实会话一致。
                Map<String, Object> upload = new LinkedHashMap<>();
                args.forEach((key, value) -> upload.put((String) key, value));
                if (args.get("sandbox_path") instanceof String ref && ref.startsWith(AnalysisScope.FILE_PREFIX)) {
                    try {
                        if (analysis == null || !write || !args.keySet().equals(Set.of("sandbox_path", "file_name"))
                                || !"report.xlsx".equals(args.get("file_name"))) throw new SecurityException();
                        upload.remove("sandbox_path");
                        upload.put("content_base64", analysis.take(client, token, request, ref, currentAccess(token)));
                    } catch (RuntimeException invalid) {
                        return ToolInvocationResult.denied("分析文件失效或未获授权，未上传。", "ANALYSIS_EXPORT_DENIED");
                    }
                }
                upload.put("session_id", request.sessionId());
                payload.put("args", upload);
            } else {
                payload.put("args", args);
            }
            payload.put("requestId", callId);
            // 会话和确认编号取自运行时，不从模型输入的 args 读取。
            payload.put("sessionId", request.sessionId());
            payload.put("confirmId", request.confirmId());
            if (request.deadlineEpochMs() > 0) payload.put("deadlineEpochMs", request.deadlineEpochMs());
            if (viewedVersions.containsKey(code)) payload.put("expectedMetadataVersion", viewedVersions.get(code));
            if (input.get("skillCode") instanceof String skill && !skill.isBlank()) payload.put("skillCode", skill);
        }
        var cap = !details && EndpointCallTiming.isKnowledgeSearch(code) ? EndpointCallTiming.KNOWLEDGE_GATEWAY_TIMEOUT
                : write ? EndpointCallTiming.WRITE_GATEWAY_TIMEOUT : client.defaultTimeout();
        var timeout = EndpointCallTiming.limit(cap, request.deadlineEpochMs());
        var call = new EndpointAudit(callId, code);
        return call.withResult(invokeEndpoint(token, request.traceId(), viewedVersions, details, code, write, operationId,
                payload, timeout, call));
    }

    private ToolInvocationResult invokeEndpoint(String token, String traceId, Map<String, String> viewedVersions,
            boolean details, String code, boolean write, String operationId, Map<String, Object> payload,
            java.time.Duration timeout, EndpointAudit call) {
        if (timeout.isZero()) return operationNotSent(write);
        try {
            String bodyJson = writeJson(payload);
            call.outcome = EndpointOutcome.UNKNOWN;
            GatewayClient.Response response = client.postJson(details ? DETAILS_PATH : ENDPOINT_CALL_PATH,
                    bodyJson, token, timeout, traceId);
            call.outcome = response.outcome() != null ? response.outcome() : response.ok() ? EndpointOutcome.COMPLETED
                    : response.status() == 408 || response.status() >= 500 ? EndpointOutcome.UNKNOWN : EndpointOutcome.REJECTED;
            if (!response.ok()) {
                if (!details && response.status() == 409
                        && "ENDPOINT_CONTRACT_CHANGED".equals(readJson(response.body()).get("code")))
                    return ToolInvocationResult.denied("接口说明已更新，本次未执行，请重新读取详情后填写参数",
                            "ENDPOINT_CONTRACT_CHANGED");
                if (!details && response.outcome() == EndpointOutcome.NOT_SENT)
                    return operationNotSent(write);
                if (write && (response.outcome() == EndpointOutcome.UNKNOWN
                        || (response.outcome() == null && (response.status() == 408 || response.status() >= 500)))
                        && !authorizationUnavailable(response)) return receiptMissing(operationId);
                if (!details && response.status() == 400) {
                    var rejection = readArgumentProblem(code, response.body());
                    if (rejection != null) return rejection;
                }
                return mapFailure(response);
            }
            Map<String, Object> body = readJson(response.body());
            if (details) {
                if (!code.equals(body.get("endpointCode")) || !(body.get("paramSchema") instanceof Map<?, ?>)) {
                    return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
                }
                if (body.remove("metadataVersion") instanceof String version && version.matches("[a-f0-9]{64}"))
                    viewedVersions.put(code, version);
                if (EXPORT_UPLOAD.equals(code)) describeExportForModel(body);
                return ToolInvocationResult.ok(writeJson(body), Map.of());
            }
            if (operationId != null) body.put("operationId", operationId);
            return mapSuccess(body, code);
        } catch (GatewayClient.GatewayUnavailableException e) {
            if (e.wasNotSent()) {
                call.outcome = EndpointOutcome.NOT_SENT;
                return operationNotSent(write);
            }
            if (write) return receiptMissing(operationId);
            return e.isTimeout() ? ToolInvocationResult.timeout(UnifiedErrors.TIMEOUT)
                    : ToolInvocationResult.error(AgentErrorCode.RUNTIME_UNAVAILABLE, "网关不可用");
        } catch (IllegalArgumentException e) {
            if (write) return receiptMissing(operationId);
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
        }
    }

    private ToolInvocationResult readArgumentProblem(String code, String body) {
        Map<String, Object> problem;
        try {
            problem = readJson(body);
        } catch (IllegalArgumentException e) {
            return null;
        }
        if (!(problem.get("code") instanceof String reason)) return null;
        if ("SCHEDULED_INVALID_INPUT".equals(reason) && ScheduledTaskCapability.isManagementEndpoint(code)
                && problem.get("error") instanceof String message) {
            return ToolInvocationResult.denied(message, reason);
        }
        // 自动选列的参数错误在所有业务接口使用同一协议。
        if (("INVALID_RESULT_FIELD".equals(reason) || ("doctor.performance".equals(code) && "INVALID_METRIC".equals(reason)))
                && problem.get("message") instanceof String message) {
            return ToolInvocationResult.denied(message, reason);
        }
        return null;
    }

    private static final class EndpointAudit {
        private final String requestId;
        private final String endpointCode;
        private EndpointOutcome outcome = EndpointOutcome.NOT_SENT;

        private EndpointAudit(String requestId, String endpointCode) {
            this.requestId = requestId;
            this.endpointCode = endpointCode;
        }

        private ToolInvocationResult withResult(ToolInvocationResult result) {
            if (requestId == null) return result;
            var meta = new LinkedHashMap<>(result.meta());
            meta.put("endpointRequestId", requestId);
            meta.put("endpointCode", endpointCode);
            meta.put("endpointOutcome", outcome.name());
            return new ToolInvocationResult(result.status(), result.content(), result.data(), result.errorCode(), result.errorMessage(), meta);
        }
    }

    private static ToolInvocationResult operationNotSent(boolean write) {
        return new ToolInvocationResult(ToolInvocationStatus.ERROR,
                write ? "本次写请求未送达业务服务。请告知用户当前故障，恢复后可按原操作重新提交。" : "本次查询未送达业务服务，请稍后重试。",
                Map.of(), AgentErrorCode.RUNTIME_UNAVAILABLE, "ENDPOINT_NOT_SENT", Map.of());
    }

    private static ToolInvocationResult receiptMissing(String operationId) {
        String next = operationId == null ? "请使用该业务提供的查证入口。"
                : "操作编号 " + operationId + "。用 scheduled-task.receipt 查询这次管理操作的回执。";
        return new ToolInvocationResult(ToolInvocationStatus.ERROR,
                "未收到可靠的写入回执。" + next + "无法确认时请如实告诉用户结果待核实，禁止自动重发写操作。",
                operationId == null ? Map.of() : Map.of("operationId", operationId), AgentErrorCode.TOOL_FAILED,
                operationId == null ? "ENDPOINT_WRITE_OUTCOME_UNKNOWN" : "SCHEDULED_OUTCOME_UNCONFIRMED", Map.of());
    }

    private ToolInvocationResult runScript(String token, ToolInvocationRequest request, Map<String, ViewedScripts> viewedScripts) {
        Map<String, Object> input = request.arguments();
        if (scripts == null || !(input.get("skillCode") instanceof String code)
                || !(input.get("script") instanceof String script) || !(input.get("args") instanceof List<?> values)
                || values.stream().anyMatch(value -> !(value instanceof String)))
            return ToolInvocationResult.denied(UnifiedErrors.FORBIDDEN, "SKILL_SCRIPT_INVALID");
        ViewedScripts view = viewedScripts.get(code);
        if (view == null) return ToolInvocationResult.denied("请先用 skill_details 读取本轮可执行的技能入口", "SKILL_DETAILS_REQUIRED");
        var entry = view.entries().get(script);
        if (entry == null) return ToolInvocationResult.denied("请从本轮技能详情选择脚本入口", "SCRIPT_ENTRY_INVALID");
        if (entry.parameters() != null) {
            long required = entry.parameters().stream().filter(SkillScriptContract.Parameter::required).count();
            int maximum = entry.parameters().size();
            if (values.size() < required || values.size() > maximum)
                return ToolInvocationResult.denied("该脚本要求 " + required + " 至 " + maximum + " 个位置参数，请按技能详情顺序填写", "SCRIPT_ARGUMENTS_INVALID");
        }
        try {
            // 工作区身份只取自本轮可信上下文，且延迟到附件授权和入口校验成功后才打开。
            return ToolInvocationResult.ok(scripts.run(token, code, script, values.stream().map(String.class::cast).toList(),
                    view.revision(), snapshots == null ? null : () -> snapshots.openScript(request)), Map.of());
        } catch (RevisionChanged e) {
            viewedScripts.remove(code, view);
            return ToolInvocationResult.denied("技能已更新，脚本尚未执行。请重新读取技能详情和参数", "SKILL_REVISION_CHANGED");
        } catch (SkillScriptRunner.ScriptRejected e) {
            return ToolInvocationResult.denied(e.getMessage(), e.code());
        } catch (io.agentscope.harness.agent.sandbox.SandboxException.ExecTimeoutException e) {
            return ToolInvocationResult.timeout("技能脚本执行超时");
        } catch (ApiException e) {
            if (e.status().is5xxServerError()) return ToolInvocationResult.error(AgentErrorCode.RUNTIME_UNAVAILABLE, "技能附件暂时无法读取");
            return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "SKILL_ATTACHMENT_UNAVAILABLE");
        } catch (Exception e) {
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "技能脚本执行失败");
        }
    }

    private ToolInvocationResult resolveSkill(String token, Map<String, Object> input, Map<String, ViewedScripts> viewedScripts) {
        if (!(input.get("skillCode") instanceof String code) || !code.matches("skill_[a-f0-9]{32}"))
            return ToolInvocationResult.denied(UnifiedErrors.NOT_FOUND_OR_FORBIDDEN, "SKILL_CODE_INVALID");
        try {
            viewedScripts.remove(code);
            GatewayClient.Response response = client.postJson(SKILL_DETAILS_PATH, writeJson(Map.of("skillCode", code)), token);
            if (!response.ok()) return mapFailure(response);
            Map<String, Object> body = readJson(response.body());
            if (!code.equals(body.get("skillCode")) || !(body.get("content") instanceof String))
                return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
            if (Boolean.TRUE.equals(body.get("hasAttachment")) && body.get("revision") instanceof Number revision) {
                describeScripts(token, code, revision.longValue(), body, viewedScripts);
            }
            return ToolInvocationResult.ok(writeJson(body), Map.of());
        } catch (GatewayClient.GatewayUnavailableException e) {
            return e.isTimeout() ? ToolInvocationResult.timeout(UnifiedErrors.TIMEOUT)
                    : ToolInvocationResult.error(AgentErrorCode.RUNTIME_UNAVAILABLE, "网关不可用");
        } catch (IllegalArgumentException e) {
            return ToolInvocationResult.error(AgentErrorCode.TOOL_FAILED, "GATEWAY_INVALID_RESPONSE");
        }
    }

    private void describeScripts(String token, String code, long revision, Map<String, Object> body, Map<String, ViewedScripts> viewedScripts) {
        if (scripts == null) {
            body.put("scriptStatus", "本轮未开启技能脚本执行");
            return;
        }
        try {
            List<SkillScriptContract.Entry> entries = body.get("scriptEntries") == null
                    ? scripts.entries(token, code, revision).stream()
                            .map(e -> new SkillScriptContract.Entry(e.path(), e.interpreter(), null, null)).toList()
                    : mapper.convertValue(body.get("scriptEntries"), SCRIPT_ENTRIES);
            body.put("scriptEntries", entries);
            if (entries.isEmpty()) body.put("scriptStatus", "附件没有受支持的脚本入口");
            else viewedScripts.put(code, new ViewedScripts(revision, entries.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                    SkillScriptContract.Entry::path, java.util.function.Function.identity()))));
        } catch (RevisionChanged e) {
            body.put("scriptStatus", "技能已更新，请重新读取技能详情");
        } catch (ApiException | IllegalArgumentException e) {
            body.put("scriptStatus", "技能附件暂时无法读取");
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
        if (EXPORT_UPLOAD.equals(code) && body.get("rows") instanceof List<?> list) {
            body.put("rows", list.stream().map(row -> {
                if (!(row instanceof Map<?, ?> data)) return row;
                var visible = new LinkedHashMap<>(data);
                visible.remove("storage_key");
                return visible;
            }).toList());
        }
        Object rows = body.get("rows");
        Map<String,Object> structured = new LinkedHashMap<>();
        structured.put("rows", rows instanceof List<?> ? rows : List.of());
        for(String field:List.of("entities","relations")) {
            Object value=body.get(field);
            if(value instanceof List<?>) structured.put(field,value);
        }
        if ("knowledge.search".equals(code)) {
            for (String field : List.of("status", "evidenceStatus", "judgment", "note", "usedCapability")) {
                if (body.get(field) instanceof String value) structured.put(field, value);
            }
            if (body.get("excerptLimited") instanceof Boolean limited) structured.put("excerptLimited", limited);
        }
        boolean truncated = Boolean.TRUE.equals(body.get("truncated"));
        if (truncated) body.put("resultCoverage", "业务响应只包含本次返回的数据。如需更多，请缩小查询范围或使用接口明确提供的续查方式。");
        String content = writeJson(body);
        // 大型结果按 JSON 层级换行，转存后可逐段读取列表中的条目。
        if (content.length() > 24000) {
            try { content = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(body); }
            catch (com.fasterxml.jackson.core.JsonProcessingException ignored) { /* 保留已经完整序列化的正文。 */ }
        }
        return ToolInvocationResult.ok(content, structured,
                Map.of("endpointCode", code, "truncated", truncated,
                        "rowCount", rows instanceof List<?> list ? list.size() : 0));
    }

    @SuppressWarnings("unchecked")
    private static void describeExportForModel(Map<String, Object> body) {
        var params = (Map<String, Object>) body.get("paramSchema");
        if (params.get("properties") instanceof Map<?,?> fields) {
            fields.remove("content_base64");
            fields.remove("session_id");
            if (params.get("required") instanceof List<?> required) {
                var modelFields = new ArrayList<Object>(required);
                modelFields.remove("content_base64");
                modelFields.remove("session_id");
                if (fields.containsKey("sandbox_path")) modelFields.add("sandbox_path");
                params.put("required", modelFields);
            }
        }
        if (body.get("resultSchema") instanceof Map<?, ?> result && result.get("properties") instanceof Map<?, ?> resultFields) {
            if (resultFields.get("rows") instanceof Map<?, ?> rows && rows.get("items") instanceof Map<?, ?> item
                    && item.get("properties") instanceof Map<?, ?> columns) columns.remove("storage_key");
        }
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
