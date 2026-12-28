package com.djzy.assistant.agentweb.analysis;

import static com.djzy.assistant.agentweb.analysis.AnalysisData.JSON;

import com.djzy.assistant.agentstate.PlatformLiveTurnStore;
import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.session.TurnStopSignalStore;
import com.djzy.assistant.agentweb.scheduled.ScheduledReports;
import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks;
import com.djzy.assistant.common.api.AnalysisTransfer;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.AgentErrorCode;
import com.djzy.assistant.spi.tool.AnalysisScope;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.djzy.assistant.spi.tool.ToolSpec;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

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
    private final AtomicBoolean recovering = new AtomicBoolean();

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

    @Scheduled(initialDelay = 30_000, fixedDelay = 60_000)
    public void recoverOrphanWorkspaces() {
        if (!recovering.compareAndSet(false, true)) return;
        // Docker 检查和磁盘回收不占用 Spring 的共享定时线程。
        Thread.startVirtualThread(() -> {
            try {
                AnalysisWorkspace.recoverOrphans();
            } catch (IOException e) {
                LoggerFactory.getLogger(AnalysisService.class).warn("分析临时目录巡检未完成", e);
            } finally {
                recovering.set(false);
            }
        });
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
                已挂载的数据集有 args、path（首片）和 parts。遍历 range(1,parts+1)，逐片读 partPattern % i 的原始 JSON，
                不假定有 rows，不一次加载全部页。金额可用 json.load(f, parse_float=Decimal)。临时文件写 work/。
                把所需统计、分组等 JSON 写到 output/result.json。禁止打印、回传原始明细、访问网络或嵌入凭据。
                返回 sources 与结果一起解释。说明过长把 sourcesRef 的值作为 resultId 分段读。不要合并同名不同口径的字段。
                仅当前任务可用 analysisId + resultId + offset（从0开始，按 nextOffset，limit 为UTF-8字节）读取片段；
                或 analysisId + code 继续计算，默认只读挂载本任务所有已成功的分段结果，各自在 previous/<结果编号>/result.json。
                需要缩小到一份结果时才传 resultId。通过 input/manifest.json 查找本段可读的原始数据集。
                默认复用本任务已取到的原始输入，按清单中的 name 选择。明确只需指定结果时可传 includeInputs=false。
                下一段需要补查时，先看新增接口的 interface_details，再传 datasets（为新数据集使用本任务中未使用的 name）。
                平台先授权、取齐并挂载新数据再执行脚本。includeInputs=false 仍能读取本次 datasets 指定的新数据。
                可选 outputs。收到 correctable=true 后，只传 analysisId 和完整 code 即修正失败段，沿用该段的输入和结果范围。
                新建分析会清理上一个任务。不要把片段当完整结果。
                用户要求文件时 outputs 加 "files"，在 output/ 生成一个或多个 .xlsx 或 UTF-8 .csv 文件。
                文件名以字母或数字开头，只含字母、数字、空格、点、下划线和连字符，最多 32 个。
                work/ 和 output/ 位于本任务临时磁盘；可用空间、平台收取预算和执行时限仍会影响文件交付。
                无法完整生成时说明限制，不得把部分文件说成全量。
                Excel 和 CSV 按脚本生成的内容原样交付。
                CSV 原样保存，但电子表格打开时可能自动转换长编号和前导零；需要保留时使用文本导入或在 Excel 中写为文本。
                平台逐个交付附件；如果 fileStatus 为 partial 或 failed，向用户说明成功、失败或未确认的文件，不得说全部完成。
                """;
        return ToolSpec.platformWriteWithoutConfirmation(AnalysisScope.TOOL, description, Map.of("type", "object", "properties", Map.of(
                "datasets", Map.of("type", "array", "items", dataset, "minItems", 1),
                "language", Map.of("type", "string", "enum", List.of("python")),
                "outputs", Map.of("type", "array", "items", Map.of("type", "string",
                        "enum", List.of("summary", "xlsx", "files"))),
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

    private record Step(List<String> previous, String manifest, List<String> inputs, boolean files) {}

    private static final class Task {
        final String id = UUID.randomUUID().toString();
        final long owner;
        final String session;
        final String turn;
        final String period;
        final long deadline;
        final AnalysisWorkspace workspace;
        final List<AnalysisData.Batch> batches = new ArrayList<>();
        final List<ObjectNode> sources = new ArrayList<>();
        final Map<String, String> versions = new LinkedHashMap<>();
        final Map<String, String> contexts = new HashMap<>();
        final Set<String> names = new HashSet<>();
        final Map<String, AnalysisResult> results = new LinkedHashMap<>();
        Step correction;
        int corrections;

        Task(long owner, ToolInvocationRequest req, long deadline, AnalysisWorkspace workspace) {
            this.owner = owner;
            session = req.sessionId();
            turn = req.turnId();
            period = period(req);
            this.deadline = deadline;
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

        String sourcesRef() {
            return batches.size() <= 1 ? "sources" : "sources-" + batches.size();
        }

        void register(AnalysisData.Batch batch, String context) {
            batches.add(batch);
            versions.putAll(batch.versions());
            for (var input : batch.datasets()) {
                names.add(input.path("name").asText());
                sources.add(AnalysisData.source(input));
            }
            contexts.put(sourcesRef(), context);
        }

        ObjectNode response() throws IOException {
            var result = JSON.createObjectNode().put("analysisId", id);
            long size = Files.size(workspace.file(contexts.get(sourcesRef()), "manifest.json"));
            if (size <= AnalysisResult.INLINE) result.set("sources", JSON.valueToTree(sources));
            else result.put("sourcesRef", sourcesRef()).put("sourcesBytes", size);
            return result.put("coverage", sources.stream().anyMatch(s -> s.path("truncated").asBoolean())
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
            } catch (AnalysisTransfer.Retryable e) {
                clear();
                return failure("未能完整取得数据分片，未交付分析结果。", "ANALYSIS_TRANSFER");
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
                grants.get().require(current.versions.keySet());
                data.verify(current.versions);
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
                boolean wantFiles = wantsFiles(args.get("outputs"));
                clear();
                var task = new Task(uid, req, deadline, new AnalysisWorkspace(quota, reserve));
                try {
                    step = prepareStep(task, List.of(), true, wantFiles, datasets, data, viewed, grants, scope, end, active);
                    current = task;
                } finally {
                    if (current == null) task.workspace.close();
                }
            } else if (current.correction != null && args.keySet().equals(Set.of("analysisId", "code"))) {
                step = current.correction;
                current.corrections++;
            } else {
                if (current.results.isEmpty()) throw new IllegalArgumentException();
                List<String> previous;
                if (args.containsKey("resultId")) {
                    if (!(args.get("resultId") instanceof String id)) throw new IllegalArgumentException();
                    if (!current.results.containsKey(id)) throw new SecurityException();
                    previous = List.of(id);
                } else {
                    previous = List.copyOf(current.results.keySet());
                }
                if (!Set.of("analysisId", "resultId", "code", "includeInputs", "outputs", "datasets").containsAll(args.keySet())
                        || !(args.getOrDefault("includeInputs", true) instanceof Boolean include))
                    throw new IllegalArgumentException();
                List<?> datasets = List.of();
                if (args.containsKey("datasets")) {
                    if (!(args.get("datasets") instanceof List<?> requested) || requested.isEmpty())
                        throw new IllegalArgumentException();
                    datasets = requested;
                }
                boolean wantFiles = wantsFiles(args.getOrDefault("outputs", List.of("summary")));
                try {
                    step = prepareStep(current, previous, include, wantFiles, datasets, data, viewed, grants, scope, end, active);
                } catch (IOException e) {
                    if (datasets.isEmpty()) throw e;
                    check(scope, end);
                    active.run();
                    return failure("补查未完成。此前取得的数据仍可用于本次分析。", "ANALYSIS_SUPPLEMENT");
                }
            }
            Task task = current;
            task.correction = null;
            active.run();
            check(scope, end - 3000);
            String execution = UUID.randomUUID().toString();
            String id = "R" + (task.results.size() + 1);
            var dir = task.workspace.directory(id);
            var output = sandbox.run(execution, task.workspace, step.previous, step.manifest, step.inputs, id, code,
                    step.files, end, active);
            check(scope, end);
            var summary = output.error() == null ? AnalysisResult.inspect(dir.resolve("result.json"), end, active) : null;
            grants.get().require(task.versions.keySet());
            data.verify(task.versions);
            active.run();
            check(scope, end);
            var result = task.response().put("executionId", execution);
            if (summary == null || (step.files && output.files().isEmpty())
                    || (!step.files && !output.files().isEmpty())) {
                task.workspace.discardInputs(id);
                if (step.files) task.workspace.discardInputs("artifact-" + id);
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
                    JSON.writeValueAsString(task.versions));
            active.run();
            check(scope, end);
            if (step.files) {
                ReportFiles.Delivery delivery;
                try {
                    var attachments = output.files().stream().map(file -> new ReportFiles.Attachment(file.name(),
                            task.workspace.file("artifact-" + id, file.file()))).toList();
                    delivery = files.saveBatch(req, uid, scheduledRun, attachments, task.versions, () -> {
                                check(scope, end);
                                data.verify(task.versions);
                                if (owner(req) != uid) throw new SecurityException();
                                check(scope, end);
                            });
                } finally {
                    task.workspace.discardInputs("artifact-" + id);
                }
                var delivered = delivery.saved().stream().map(file -> Map.of("id", file.id(), "name", file.name())).toList();
                if (scheduledRun != null) {
                    var states = new java.util.LinkedHashMap<String, Object>();
                    for (var file : delivery.saved()) states.put(file.name(), Map.of("status", "success"));
                    for (var file : delivery.failed()) states.put(file.name(),
                            Map.of("status", file.status(), "message", file.message()));
                    scheduled.getObject().recordDelivery(scheduledRun, req.sessionId(), req.turnId(), JSON.writeValueAsString(states));
                }
                result.set("artifacts", JSON.valueToTree(delivered));
                result.set("fileFailures", JSON.valueToTree(delivery.failed()));
                if (!delivery.failed().isEmpty()) result.put("status", "partial");
                result.put("fileStatus", delivery.failed().isEmpty() ? "success"
                        : delivered.isEmpty() ? "failed" : "partial");
                var failures = delivery.failed().stream().map(file -> Map.of("name", file.name(),
                        "message", file.message())).toList();
                return ToolInvocationResult.ok(result.toString(), Map.of(),
                        scheduledRun == null ? Map.of("analysisArtifacts", delivered, "analysisFileFailures", failures) : Map.of());
            }
            return ToolInvocationResult.ok(result.toString(), Map.of());
        }

        private Step prepareStep(Task task, List<String> previous, boolean include, boolean wantFiles, List<?> datasets,
                                 AnalysisData data, Map<String, String> viewed, Supplier<Access> grants,
                                 AnalysisScope scope, long end, Runnable active) throws Exception {
            if (!include && datasets.isEmpty())
                return new Step(previous, task.contexts.get(task.sourcesRef()), List.of(), wantFiles);

            var staged = new ArrayList<String>();
            boolean ready = false;
            try {
                AnalysisData.Batch added = null;
                String context = null;
                if (!datasets.isEmpty()) {
                    var access = grants.get();
                    for (var item : datasets) {
                        if (!(item instanceof Map<?, ?> ds) || !(ds.get("endpointCode") instanceof String endpoint))
                            throw new IllegalArgumentException();
                        access.require(Set.of(endpoint));
                    }
                    String directory = stage(task.workspace, staged, "data-");
                    added = data.prepare(datasets, viewed, task.names, task.workspace, directory, active);
                    var versions = new LinkedHashMap<>(task.versions);
                    for (var entry : added.versions().entrySet()) {
                        String old = versions.putIfAbsent(entry.getKey(), entry.getValue());
                        if (old != null && !old.equals(entry.getValue())) throw new SecurityException();
                    }
                    grants.get().require(versions.keySet());
                    data.verify(versions);
                    var sources = new ArrayList<>(task.sources);
                    added.datasets().stream().map(AnalysisData::source).forEach(sources::add);
                    context = stage(task.workspace, staged, "context-");
                    AnalysisData.writeManifest(task.workspace, context, sources);
                }

                var mountDirs = new ArrayList<String>();
                var entries = new ArrayList<ObjectNode>();
                for (var batch : task.batches) {
                    if (include) {
                        mountDirs.add(batch.directory());
                        entries.addAll(batch.datasets());
                    } else {
                        batch.datasets().stream().map(AnalysisData::source).forEach(entries::add);
                    }
                }
                if (added != null) {
                    mountDirs.add(added.directory());
                    entries.addAll(added.datasets());
                }
                String manifest = stage(task.workspace, staged, "manifest-");
                AnalysisData.writeManifest(task.workspace, manifest, entries);
                check(scope, end - 3000);
                active.run();
                if (added != null) task.register(added, context);
                ready = true;
                return new Step(previous, manifest, List.copyOf(mountDirs), wantFiles);
            } finally {
                if (!ready) staged.forEach(task.workspace::discardInputs);
            }
        }

        private String stage(AnalysisWorkspace workspace, List<String> staged, String prefix) throws IOException {
            String directory = prefix + UUID.randomUUID();
            staged.add(directory);
            workspace.directory(directory);
            return directory;
        }

        private ObjectNode read(Map<String, Object> args) throws Exception {
            if (!Set.of("analysisId", "resultId", "offset", "limit").containsAll(args.keySet())
                    || !(args.get("resultId") instanceof String id)) throw new IllegalArgumentException();
            var data = current.results.get(id);
            String context = current.contexts.get(id);
            if (context != null) {
                var path = current.workspace.file(context, "manifest.json");
                data = new AnalysisResult(path, Files.size(path), "object", 1);
            }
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

        private static boolean wantsFiles(Object outputs) {
            if (List.of("summary").equals(outputs)) return false;
            if (List.of("summary", "xlsx").equals(outputs) || List.of("xlsx", "summary").equals(outputs)) return true;
            if (List.of("summary", "files").equals(outputs) || List.of("files", "summary").equals(outputs)) return true;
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
