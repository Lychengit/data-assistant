package com.djzy.assistant.agentweb.analysis;

import static com.djzy.assistant.agentweb.analysis.AnalysisData.JSON;

import com.djzy.assistant.agentstate.PlatformLiveTurnStore;
import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.session.TurnStopSignalStore;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.AnalysisScope;
import com.djzy.assistant.spi.tool.ToolCategory;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.scheduling.annotation.Scheduled;

/** 同步分析，不跨轮恢复。角色通过现有技能授权和接口绑定决定可用范围。 */
public final class AnalysisService {
    private final String skill;
    private final AnalysisSandbox sandbox;
    private final SessionOwnership sessions;
    private final PlatformLiveTurnStore live;
    private final TurnStopSignalStore stops;
    private final SqlMapper sql;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public AnalysisService(String skill, String image, DataSource db, PlatformLiveTurnStore live, TurnStopSignalStore stops) {
        if (!skill.matches("skill_[a-f0-9]{32}")) throw new IllegalArgumentException("请配置专用分析技能编码");
        this.skill = skill;
        sandbox = new AnalysisSandbox(image);
        sessions = new SessionOwnership(db);
        this.live = live;
        this.stops = stops;
        sql = new SqlMapper(db, AnalysisService.class);
    }

    public String skill() { return skill; }

    public record Access(List<String> sources, boolean excel) {
        void require(Set<String> endpoints, boolean export) {
            if (endpoints.isEmpty() || !sources.containsAll(endpoints) || export && !excel) throw new SecurityException();
        }
    }

    public Access access(List<String> reads, boolean upload) {
        return new Access(reads.stream().filter(AnalysisData.SOURCES::contains).toList(), upload);
    }

    public ToolSpec spec(Access access) {
        var dataset = Map.of("type", "object", "properties", Map.of(
                "name", Map.of("type", "string", "pattern", "^[A-Za-z][A-Za-z0-9_]{0,47}$"),
                "endpointCode", Map.of("type", "string", "enum", access.sources),
                "args", Map.of("type", "object", "additionalProperties", true)),
                "required", List.of("name", "endpointCode", "args"), "additionalProperties", false);
        String description = """
                复杂临时分析。先读取每个接口的 interface_details，首次传 datasets、language=python、code、outputs=["summary"]。
                一次规划多期取数，按需选择字段。Python 3.12 可用 pandas、numpy、openpyxl。工作目录下 input/manifest.json
                的 datasets 列出 name、path、recordCount 和已有覆盖信息。每份 input/<name>.json 是行对象数组，金额可用 Decimal。
                临时文件写 work/。将非空的扁平统计对象（最多32项，数值、布尔或短文本，不含明细）写入 output/result.json。
                禁止打印明细、访问网络或嵌入凭据。只在 correctable=true 时用 analysisId 和修正后的完整 code 重试。
                """ + (access.excel ? """
                用户明确要 Excel 时 outputs 加 "xlsx"，生成 output/report.xlsx，仅保留普通值，禁用公式。拿到 sandbox_path 后
                通过 call_interface 调用 doctor.export.upload，args 只传 sandbox_path 和 file_name=report.xlsx，等待用户确认。
                """ : "");
        return ToolSpec.read(AnalysisScope.TOOL, description, Map.of("type", "object", "properties", Map.of(
                "datasets", Map.of("type", "array", "items", dataset, "minItems", 1, "maxItems", 12),
                "language", Map.of("type", "string", "enum", List.of("python")),
                "outputs", Map.of("type", "array", "items", Map.of("type", "string",
                        "enum", access.excel ? List.of("summary", "xlsx") : List.of("summary"))),
                "analysisId", Map.of("type", "string"), "code", Map.of("type", "string", "maxLength", 65536)),
                "additionalProperties", false), ToolCategory.SANDBOX_SCRIPT);
    }

    private long owner(ToolInvocationRequest req) {
        Long id = sessions.ownerId(req.userId(), req.sessionId());
        if (id == null || req.turnId() == null || stops.isRequested(req.sessionId(), req.turnId())
                || live.load(req.userId(), req.sessionId()).filter(s -> req.turnId().equals(s.getTurnId())).isEmpty())
            throw new SecurityException();
        return id;
    }

    private record Task(String id, long owner, String session, String turn, long deadline,
                        boolean excel, AnalysisData.Batch batch, int attempts) {}

    public final class Turn {
        private volatile Task retry;

        public ToolInvocationResult invoke(GatewayClient client, String token, ToolInvocationRequest req,
                Map<String, String> viewed, Supplier<Access> grants) {
            if (!(req.attributes().get(AnalysisScope.KEY) instanceof AnalysisScope scope)
                    || !scope.enter(() -> retry = null)) return denied();
            try {
                long uid = owner(req);
                if (!running.add(uid)) return ToolInvocationResult.denied("已有分析正在运行", "ANALYSIS_BUSY");
                try {
                    return analyze(client, token, req, viewed, grants, scope, uid);
                } finally {
                    running.remove(uid);
                }
            } catch (TimeoutException e) {
                retry = null;
                return new ToolInvocationResult(ToolInvocationStatus.TIMEOUT, "同步分析时间不足，未交付结果，请缩小范围。",
                        Map.of(), AgentErrorCode.TOOL_TIMEOUT, "ANALYSIS_TIMEOUT", Map.of());
            } catch (SecurityException e) {
                retry = null;
                return denied();
            } catch (IllegalArgumentException e) {
                return ToolInvocationResult.denied("请核对分析参数、本轮接口详情、字段和数据规模。", "ANALYSIS_INPUT");
            } catch (Exception e) {
                retry = null;
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return failure("取数或隔离执行未完成，未交付结果。", "ANALYSIS_UNAVAILABLE");
            } finally {
                if (!scope.active()) retry = null;
                scope.leave();
            }
        }

        private ToolInvocationResult analyze(GatewayClient client, String token, ToolInvocationRequest req,
                Map<String, String> viewed, Supplier<Access> grants, AnalysisScope scope, long uid) throws Exception {
            Task previous = retry;
            retry = null;
            var args = req.arguments();
            if (!(args.get("code") instanceof String code) || code.isBlank() || code.length() > 65536)
                throw new IllegalArgumentException();
            long now = System.currentTimeMillis();
            long deadline = Math.min(now + 600_000, req.deadlineEpochMs() - 15_000);
            boolean correction = args.containsKey("analysisId");
            if (correction) {
                if (!args.keySet().equals(Set.of("code", "analysisId")) || previous == null
                        || !previous.id.equals(args.get("analysisId")) || previous.owner != uid
                        || !previous.session.equals(req.sessionId()) || !previous.turn.equals(req.turnId()))
                    throw new SecurityException();
                deadline = Math.min(deadline, previous.deadline);
            }
            // SDK 同步工具另有 5 分钟等待上限，留出停止和交付时间。
            long end = Math.min(deadline, now + 280_000);
            check(scope, end - 3000);
            var data = new AnalysisData(client, token, skill, req, end);
            Task task;
            if (correction) {
                grants.get().require(previous.batch.versions().keySet(), previous.excel);
                data.verify(previous.batch.versions(), previous.excel);
                task = previous;
            } else {
                if (!args.keySet().equals(Set.of("code", "datasets", "language", "outputs"))
                        || !"python".equals(args.get("language")) || !(args.get("datasets") instanceof List<?> datasets)
                        || datasets.isEmpty() || datasets.size() > 12 || !(args.get("outputs") instanceof List<?> outputs)
                        || !(outputs.equals(List.of("summary")) || outputs.equals(List.of("summary", "xlsx"))
                                || outputs.equals(List.of("xlsx", "summary")))) throw new IllegalArgumentException();
                boolean excel = outputs.contains("xlsx");
                var access = grants.get();
                for (var item : datasets) {
                    if (!(item instanceof Map<?, ?> ds) || !(ds.get("endpointCode") instanceof String codeName))
                        throw new IllegalArgumentException();
                    access.require(Set.of(codeName), excel);
                }
                var batch = data.prepare(datasets, viewed, excel);
                task = new Task(UUID.randomUUID().toString(), uid, req.sessionId(), req.turnId(), deadline, excel, batch, 0);
            }
            check(scope, end - 3000);
            if (!correction) grants.get().require(task.batch.versions().keySet(), task.excel);
            if (owner(req) != uid) throw new SecurityException();
            check(scope, end - 3000);
            String execution = UUID.randomUUID().toString();
            var output = sandbox.run(execution, task.batch.files(), code, task.excel, end, () -> {
                if (!scope.active() || owner(req) != uid) throw new SecurityException();
            });
            check(scope, end);
            grants.get().require(task.batch.versions().keySet(), task.excel);
            data.verify(task.batch.versions(), task.excel);
            if (owner(req) != uid) throw new SecurityException();
            check(scope, end);
            var result = JSON.createObjectNode().put("analysisId", task.id).put("executionId", execution);
            JsonNode summary = safeSummary(output.summary());
            if (summary == null || task.excel != (output.xlsx() != null)) {
                boolean again = task.attempts < 2 && task.deadline > System.currentTimeMillis() + 5000;
                if (again) retry = new Task(task.id, uid, task.session, task.turn, task.deadline, task.excel,
                        task.batch, task.attempts + 1);
                result.put("status", "failed").put("correctable", again)
                        .put("error", output.error() == null ? "InvalidOutput" : output.error());
                return new ToolInvocationResult(ToolInvocationStatus.ERROR, result.toString(), Map.of(),
                        AgentErrorCode.TOOL_FAILED, "ANALYSIS_SCRIPT", Map.of("correctable", again));
            }
            result.put("status", "success").put("coverage", task.batch.sources().stream()
                    .anyMatch(s -> s.path("truncated").asBoolean()) ? "已截断，仅限本批" : "仅限本批，未验证全量");
            result.set("sources", JSON.valueToTree(task.batch.sources()));
            result.set("summary", summary);
            if (task.excel) {
                String ref = AnalysisScope.FILE_PREFIX + UUID.randomUUID();
                byte[] content = Base64.getDecoder().decode(output.xlsx());
                String versions = JSON.writeValueAsString(task.batch.versions());
                String session = req.sessionId();
                scope.offer(ref, prompt -> sql.write("stage", Map.of("prompt", prompt, "owner", uid, "session", session,
                        "ref", ref, "versions", versions, "content", content)));
                result.put("sandbox_path", ref).put("fileStatus", "待用户确认上传");
            }
            return ToolInvocationResult.ok(result.toString(), Map.of());
        }
    }

    private static void check(AnalysisScope scope, long end) throws TimeoutException {
        if (!scope.active() || Thread.currentThread().isInterrupted() || end <= System.currentTimeMillis())
            throw new TimeoutException();
    }

    private static JsonNode safeSummary(String raw) {
        if (raw == null) return null;
        try {
            var node = JSON.readTree(raw);
            if (!node.isObject() || node.isEmpty() || node.size() > 32) return null;
            var keys = node.fieldNames();
            while (keys.hasNext()) {
                String key = keys.next();
                var value = node.get(key);
                if (!key.matches("[\\p{L}\\p{N}_ .%()（）-]{1,48}") || !(value.isNumber() || value.isBoolean()
                        || value.isTextual() && value.asText().length() <= 128 && value.asText().chars()
                                .noneMatch(Character::isISOControl))) return null;
            }
            return node;
        } catch (Exception invalid) {
            return null;
        }
    }

    private static ToolInvocationResult denied() {
        return ToolInvocationResult.denied("本轮无权使用该分析、数据或引用，未交付结果。", "ANALYSIS_DENIED");
    }

    private static ToolInvocationResult failure(String text, String reason) {
        return new ToolInvocationResult(ToolInvocationStatus.ERROR, text, Map.of(), AgentErrorCode.TOOL_FAILED, reason, Map.of());
    }

    /** 仅已有确认恢复链路调用。原子领取后再次核验来源授权，写请求仍须网关消费原凭据。 */
    public String take(GatewayClient client, String token, ToolInvocationRequest req, String ref, Access access) {
        if (req.confirmId() == null || req.confirmId().isBlank()) throw new SecurityException();
        long uid = owner(req);
        try {
            var rows = sql.<com.djzy.assistant.common.persistence.mybatis.SqlRow>list("take", Map.of("owner", uid, "session", req.sessionId(), "login", req.userId(),
                    "confirm", req.confirmId(), "ref", ref));
            if (rows.size() != 1) throw new SecurityException();
            var row = rows.getFirst();
            Map<String, String> versions = JSON.readValue(row.getString("versions"), new TypeReference<>() {});
            access.require(versions.keySet(), true);
            new AnalysisData(client, token, skill, req, req.deadlineEpochMs()).verify(versions, true);
            if (owner(req) != uid) throw new SecurityException();
            return Base64.getEncoder().encodeToString(row.getObject("content", byte[].class));
        } catch (Exception e) {
            throw new SecurityException();
        }
    }

    public void discard(String login, String session, String prompt) {
        Long uid = sessions.ownerId(login, session);
        if (uid != null) sql.write("discard", Map.of("owner", uid, "session", session, "prompt", prompt));
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void expire() { sql.write("expire", Map.of()); }
}
