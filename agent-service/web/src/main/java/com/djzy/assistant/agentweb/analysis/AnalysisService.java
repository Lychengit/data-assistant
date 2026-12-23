package com.djzy.assistant.agentweb.analysis;

import static com.djzy.assistant.agentweb.analysis.AnalysisData.JSON;

import com.djzy.assistant.agentstate.PlatformLiveTurnStore;
import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.session.TurnStopSignalStore;
import com.djzy.assistant.agentweb.scheduled.ScheduledReports;
import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.AnalysisScope;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.nio.file.Files;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;

/** 同步分析，不跨轮恢复。数据源由当前用户授权与业务接口能力共同决定。 */
public final class AnalysisService {
    private final AnalysisSandbox sandbox;
    private final long quota;
    private final long reserve;
    private final SessionOwnership sessions;
    private final PlatformLiveTurnStore live;
    private final TurnStopSignalStore stops;
    private final ReportFiles files;
    private final ObjectProvider<ScheduledTasks> scheduled;
    private final Set<Long> running = ConcurrentHashMap.newKeySet();

    public AnalysisService(String image, DataSource db, PlatformLiveTurnStore live, TurnStopSignalStore stops,
                           ReportFiles files, ObjectProvider<ScheduledTasks> scheduled, long quota, long reserve) {
        if (quota <= 0 || reserve < 0) throw new IllegalArgumentException();
        this.quota = quota;
        this.reserve = reserve;
        this.files = files;
        this.scheduled = scheduled;
        sandbox = new AnalysisSandbox(image);
        sessions = new SessionOwnership(db);
        this.live = live;
        this.stops = stops;
    }

    public record Access(List<String> sources) {
        public void require(Set<String> endpoints) {
            if (endpoints.isEmpty() || !sources.containsAll(endpoints)) throw new SecurityException();
        }
    }

    public static Map<String, String> sources(String versions) {
        try {
            return JSON.readValue(versions, new TypeReference<>() {});
        } catch (Exception invalid) {
            throw new SecurityException();
        }
    }

    public static void verifySources(GatewayClient client, String token, Map<String, String> versions) {
        try {
            new AnalysisData(client, token, null, System.currentTimeMillis() + 15000).verify(versions);
        } catch (Exception e) {
            throw new SecurityException();
        }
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
                的 datasets 按 name 提供 resultSchema 字段说明、context 本次口径、contextChanges 分片口径变化、覆盖和取数时点。
                首次有 args、path（首片）和 parts。遍历 range(1,parts+1)，逐片读 partPattern % i 的原始 JSON，
                不假定有 rows，不一次加载全部页。金额可用 json.load(f, parse_float=Decimal)。临时文件写 work/。
                把所需统计、分组等 JSON 写到 output/result.json。禁止打印、回传原始明细、访问网络或嵌入凭据。
                返回 sources 与结果一起解释。说明过长用 resultId="sources" 分段读。不要合并同名不同口径的字段。
                仅当前任务可用 analysisId + resultId + offset（从0开始，按 nextOffset，limit 为UTF-8字节）读取片段；
                或 analysisId + resultId + code 继续计算，只读 previous/<resultId>/result.json 和 input/manifest.json，
                需要原始输入再传 includeInputs=true，可选 outputs。仅 correctable=true 时只传 analysisId 和完整 code 修正。
                新建分析会清理上一个任务。不要把片段当完整结果。
                本人或当前计划明确要求 Excel 时 outputs 加 "xlsx"，生成 output/report.xlsx，仅保留普通值，禁用公式。
                平台核验后自动登记聊天附件，无需确认或二次上传。定时任务每期仅一个附件，勿再调用 save_scheduled_report。
                """;
        return ToolSpec.platformWriteWithoutConfirmation(AnalysisScope.TOOL, description, Map.of("type", "object", "properties", Map.of(
                "datasets", Map.of("type", "array", "items", dataset, "minItems", 1),
                "language", Map.of("type", "string", "enum", List.of("python")),
                "outputs", Map.of("type", "array", "items", Map.of("type", "string",
                        "enum", List.of("summary", "xlsx"))),
                "resultId", Map.of("type", "string"), "includeInputs", Map.of("type", "boolean"),
                "offset", Map.of("type", "integer", "minimum", 0),
                "limit", Map.of("type", "integer", "minimum", 4, "maximum", AnalysisResult.INLINE),
                "analysisId", Map.of("type", "string"), "code", Map.of("type", "string", "maxLength", 65536)),
                "additionalProperties", false));
    }

    private long owner(ToolInvocationRequest req) {
        Long id = sessions.ownerId(req.userId(), req.sessionId());
        if (id == null || req.turnId() == null || stops.isRequested(req.sessionId(), req.turnId())
                || live.load(req.userId(), req.sessionId()).filter(s -> req.turnId().equals(s.getTurnId())).isEmpty())
            throw new SecurityException();
        Run run = run(req);
        if (run != null && (run.ownerId() != id || !run.login().equals(req.userId())
                || !scheduled.getObject().executing(run, req.sessionId(), req.turnId()))) throw new SecurityException();
        return id;
    }

    private static Run run(ToolInvocationRequest request) {
        Object id = request.attributes().get(AgentTurn.ATTR_SCHEDULED_RUN);
        Object bound = request.attributes().get(ScheduledReports.ANALYSIS_RUN);
        if (id == null && bound == null) return null;
        if (!(bound instanceof Run run) || !run.id().equals(id)) throw new SecurityException();
        return run;
    }

    private record Step(String previous, boolean includeInputs, boolean excel) {}

    private static final class Task {
        final String id = UUID.randomUUID().toString();
        final long owner;
        final String session;
        final String turn;
        final String period;
        final long deadline;
        final AnalysisData.Batch batch;
        final AnalysisWorkspace workspace;
        final Map<String, AnalysisResult> results = new HashMap<>();
        Step correction;
        int corrections;

        Task(long owner, ToolInvocationRequest req, long deadline, AnalysisData.Batch batch, AnalysisWorkspace workspace) {
            this.owner = owner;
            session = req.sessionId();
            turn = req.turnId();
            period = period(req);
            this.deadline = deadline;
            this.batch = batch;
            this.workspace = workspace;
        }

        private static String period(ToolInvocationRequest req) {
            Run run = run(req);
            return run == null ? "" : run.id() + "/" + run.attempt();
        }

        void require(long uid, ToolInvocationRequest req) {
            if (uid != owner || !id.equals(req.arguments().get("analysisId")) || !session.equals(req.sessionId())
                    || !turn.equals(req.turnId()) || !period.equals(period(req))) throw new SecurityException();
        }

        ObjectNode response() throws Exception {
            var result = JSON.createObjectNode().put("analysisId", id);
            var manifest = workspace.file("context", "manifest.json");
            if (Files.size(manifest) <= AnalysisResult.INLINE) result.set("sources", JSON.valueToTree(batch.sources()));
            else result.put("sourcesRef", "sources").put("sourcesBytes", Files.size(manifest));
            return result.put("coverage", batch.sources().stream().anyMatch(s -> s.path("truncated").asBoolean())
                    ? "已截断，仅限本批" : "仅限本批，未验证全量");
        }
    }

    public final class Turn {
        private Task current;

        private void clear() {
            Task active = current;
            current = null;
            if (active != null) active.workspace.close();
        }

        public ToolInvocationResult invoke(GatewayClient client, String token, ToolInvocationRequest req,
                Map<String, String> viewed, Supplier<Access> grants) {
            if (!(req.attributes().get(AnalysisScope.KEY) instanceof AnalysisScope scope)
                    || !scope.enter(this::clear)) return denied();
            try {
                Run run = run(req);
                if (run == null ? token.startsWith("scheduled.")
                        : !token.startsWith("scheduled." + run.id() + "." + run.attempt() + ".")) throw new SecurityException();
                long uid = owner(req);
                if (!running.add(uid)) return ToolInvocationResult.denied("已有分析正在运行", "ANALYSIS_BUSY");
                try {
                    return analyze(client, token, req, viewed, grants, scope, uid);
                } finally {
                    running.remove(uid);
                }
            } catch (TimeoutException | java.net.http.HttpTimeoutException e) {
                clear();
                return new ToolInvocationResult(ToolInvocationStatus.TIMEOUT, "同步分析时间不足，未交付结果，请缩小范围。",
                        Map.of(), AgentErrorCode.TOOL_TIMEOUT, "ANALYSIS_TIMEOUT", Map.of());
            } catch (AnalysisWorkspace.Full e) {
                clear();
                return failure("分析磁盘空间或任务配额不足，未交付部分结果。", "ANALYSIS_DISK");
            } catch (AnalysisData.Incomplete e) {
                clear();
                return failure("数据分片不完整或快照不一致，未交付部分结果。", "ANALYSIS_INCOMPLETE");
            } catch (SecurityException e) {
                clear();
                return denied();
            } catch (IllegalArgumentException e) {
                return ToolInvocationResult.denied("请核对分析参数、本轮接口详情、字段和读取位置。", "ANALYSIS_INPUT");
            } catch (Exception e) {
                clear();
                if (e instanceof InterruptedException) Thread.currentThread().interrupt();
                return failure("取数或隔离执行未完成，未交付结果。", "ANALYSIS_UNAVAILABLE");
            } finally {
                if (!scope.active()) clear();
                scope.leave();
            }
        }

        private ToolInvocationResult analyze(GatewayClient client, String token, ToolInvocationRequest req,
                Map<String, String> viewed, Supplier<Access> grants, AnalysisScope scope, long uid) throws Exception {
            var args = req.arguments();
            long now = System.currentTimeMillis();
            long deadline = Math.min(now + AnalysisScope.TASK_LIMIT.toMillis(), req.deadlineEpochMs() - 15_000);
            boolean resume = args.containsKey("analysisId");
            if (resume) {
                if (current == null) throw new SecurityException();
                current.require(uid, req);
                deadline = Math.min(deadline, current.deadline);
            }
            long end = Math.min(deadline, now + AnalysisScope.CALL_LIMIT.toMillis());
            check(scope, end - 3000);
            var data = new AnalysisData(client, token, req, end);
            Runnable active = () -> {
                if (!scope.active() || owner(req) != uid) throw new SecurityException();
            };
            if (resume) {
                grants.get().require(current.batch.versions().keySet());
                data.verify(current.batch.versions());
                if (args.containsKey("offset")) {
                    var result = read(args);
                    active.run();
                    check(scope, end);
                    return ToolInvocationResult.ok(result.toString(), Map.of());
                }
            }
            if (!(args.get("code") instanceof String code) || code.isBlank() || code.length() > 65536)
                throw new IllegalArgumentException();
            Step step;
            if (!resume) {
                if (!args.keySet().equals(Set.of("code", "datasets", "language", "outputs"))
                        || !"python".equals(args.get("language")) || !(args.get("datasets") instanceof List<?> datasets)
                        || datasets.isEmpty()) throw new IllegalArgumentException();
                step = new Step(null, true, excel(args.get("outputs")));
                var access = grants.get();
                for (var item : datasets) {
                    if (!(item instanceof Map<?, ?> ds) || !(ds.get("endpointCode") instanceof String codeName))
                        throw new IllegalArgumentException();
                    access.require(Set.of(codeName));
                }
                clear();
                var workspace = new AnalysisWorkspace(quota, reserve);
                try {
                    var batch = data.prepare(datasets, viewed, workspace, active);
                    current = new Task(uid, req, deadline, batch, workspace);
                } finally {
                    if (current == null) workspace.close();
                }
                grants.get().require(current.batch.versions().keySet());
                data.verify(current.batch.versions());
            } else if (args.get("resultId") instanceof String previous) {
                if (!current.results.containsKey(previous)) throw new SecurityException();
                if (!Set.of("analysisId", "resultId", "code", "includeInputs", "outputs").containsAll(args.keySet())
                        || !(args.getOrDefault("includeInputs", false) instanceof Boolean include))
                    throw new IllegalArgumentException();
                step = new Step(previous, include, excel(args.getOrDefault("outputs", List.of("summary"))));
            } else {
                if (!args.keySet().equals(Set.of("analysisId", "code")) || current.correction == null)
                    throw new IllegalArgumentException();
                step = current.correction;
                current.corrections++;
            }
            Task task = current;
            task.correction = null;
            active.run();
            check(scope, end - 3000);
            String execution = UUID.randomUUID().toString();
            String id = "R" + (task.results.size() + 1);
            var dir = task.workspace.directory(id);
            var output = sandbox.run(execution, task.workspace, step.previous, step.includeInputs, id, code,
                    step.excel, end, active);
            check(scope, end);
            var summary = output.error() == null ? AnalysisResult.inspect(dir.resolve("result.json"), end, active) : null;
            grants.get().require(task.batch.versions().keySet());
            data.verify(task.batch.versions());
            active.run();
            check(scope, end);
            var result = task.response().put("executionId", execution);
            if (summary == null || step.excel != (output.xlsx() != null)) {
                task.workspace.discard(id);
                boolean again = task.corrections < 2 && task.deadline > System.currentTimeMillis() + 5000;
                if (again) task.correction = step;
                else clear();
                result.put("status", "failed").put("correctable", again)
                        .put("error", output.error() == null ? "InvalidOutput" : output.error());
                return new ToolInvocationResult(ToolInvocationStatus.ERROR, result.toString(), Map.of(),
                        AgentErrorCode.TOOL_FAILED, "ANALYSIS_SCRIPT", Map.of("correctable", again));
            }
            result.put("status", "success");
            summary.describe(result, id);
            task.results.put(id, summary);
            Run scheduledRun = run(req);
            if (scheduledRun != null) scheduled.getObject().recordAnalysis(scheduledRun, req.sessionId(), req.turnId(),
                    JSON.writeValueAsString(task.batch.versions()));
            active.run();
            check(scope, end);
            if (step.excel) {
                String artifact = files.save(req, uid, scheduledRun, "report.xlsx", Base64.getDecoder().decode(output.xlsx()),
                        task.batch.versions(), () -> {
                            check(scope, end);
                            data.verify(task.batch.versions());
                            if (owner(req) != uid) throw new SecurityException();
                            check(scope, end);
                        });
                result.put("artifactId", artifact).put("filename", "report.xlsx").put("fileStatus", "已登记");
                return ToolInvocationResult.ok(result.toString(), Map.of(),
                        scheduledRun == null ? Map.of("analysisArtifact", artifact) : Map.of());
            }
            return ToolInvocationResult.ok(result.toString(), Map.of());
        }

        private ObjectNode read(Map<String, Object> args) throws Exception {
            if (!Set.of("analysisId", "resultId", "offset", "limit").containsAll(args.keySet())
                    || !(args.get("resultId") instanceof String id)) throw new IllegalArgumentException();
            boolean context = "sources".equals(id);
            var path = current.workspace.file("context", "manifest.json");
            var data = context ? new AnalysisResult(path, Files.size(path), "object", 1) : current.results.get(id);
            if (data == null) throw new SecurityException();
            var result = current.response().put("status", "fragment").put("resultId", id);
            long limit = integer(args.getOrDefault("limit", AnalysisResult.INLINE));
            if (limit > AnalysisResult.INLINE || limit < 4) throw new IllegalArgumentException();
            data.read(result, integer(args.get("offset")), (int) limit);
            return result;
        }

        private static long integer(Object value) {
            if (value instanceof Integer i) return i;
            if (value instanceof Long l) return l;
            throw new IllegalArgumentException();
        }

        private static boolean excel(Object outputs) {
            if (List.of("summary").equals(outputs)) return false;
            if (List.of("summary", "xlsx").equals(outputs) || List.of("xlsx", "summary").equals(outputs)) return true;
            throw new IllegalArgumentException();
        }
    }

    private static void check(AnalysisScope scope, long end) throws TimeoutException {
        if (!scope.active() || Thread.currentThread().isInterrupted() || end <= System.currentTimeMillis())
            throw new TimeoutException();
    }

    private static ToolInvocationResult denied() {
        return ToolInvocationResult.denied("本轮无权使用该分析、数据或引用，未交付结果。", "ANALYSIS_DENIED");
    }

    private static ToolInvocationResult failure(String text, String reason) {
        return new ToolInvocationResult(ToolInvocationStatus.ERROR, text, Map.of(), AgentErrorCode.TOOL_FAILED, reason, Map.of());
    }
}
