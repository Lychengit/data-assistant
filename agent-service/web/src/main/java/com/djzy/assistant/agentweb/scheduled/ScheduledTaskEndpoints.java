package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.session.SessionCatalog;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import com.djzy.assistant.common.endpoint.AgentFieldChoice;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.web.RequestAttributes;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerMapping;

@RestController
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
@RequestMapping(ScheduledEndpointConfiguration.PREFIX)
public class ScheduledTaskEndpoints {
    private static final String UUID_PATTERN = "[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}";
    private static final String PLAN_ID_HINT = "请从本人计划列表取回计划编号 id";
    private static final String RUN_ID_HINT = "请将本人待核实执行的 lastRunId 填入 id";
    private static final String NAME_LENGTH = "任务名称 name 最多 {max} 字";
    private static final String INSTRUCTION_LENGTH = "执行指令 instruction 最多 {max} 字";
    private static final String CATCH_UP_HINT = "补跑规则 catchUp 只能填写 latest 或 all";
    private final ScheduledTasks tasks;
    private final SessionCatalog sessions;
    private final RegisteredRouteCatalog catalog;
    private final HttpServletRequest http;

    public ScheduledTaskEndpoints(ScheduledTasks tasks, SessionCatalog sessions, RegisteredRouteCatalog catalog,
            HttpServletRequest http) {
        this.tasks = tasks;
        this.sessions = sessions;
        this.catalog = catalog;
        this.http = http;
    }

    @PostMapping("/list")
    @AgentEndpoint(code = "scheduled-task.list", name = "查看我的定时任务",
            summary = "列出本人计划、下次时间、所属聊天、最近执行和待核实执行。", sideEffect = ApiKind.READ,
            requestType = NoArgs.class, responseType = Plans.class)
    public Plans list(@Valid @RequestBody ApiEnvelope<NoArgs> request) {
        CallerInfo caller = requireCaller(request);
        return Plans.from(tasks.list(caller.userId()));
    }

    @PostMapping("/history")
    @AgentEndpoint(code = "scheduled-task.history", name = "查看定时任务执行记录",
            summary = "分页查看本人计划的执行期次，包括已自动移除的一次性计划。",
            whenNotToUse = "确认某次创建、修改或删除计划的操作回执时，执行记录不能单独证明操作结果。",
            sideEffect = ApiKind.READ, requestType = HistoryArgs.class, responseType = History.class)
    public History history(@Valid @RequestBody ApiEnvelope<HistoryArgs> request) {
        CallerInfo caller = requireCaller(request);
        return tasks.history(caller.userId(), request.args());
    }

    @PostMapping("/receipt")
    @AgentEndpoint(code = "scheduled-task.receipt", name = "核对定时任务管理回执",
            summary = "使用工具返回的操作编号，核对本人创建、修改、删除或结案的管理动作是否确已提交。",
            whenNotToUse = "查看任务到期后的执行结果时请使用 scheduled-task.history。",
            sideEffect = ApiKind.READ, requestType = ReceiptArgs.class, responseType = Receipt.class)
    public Receipt receipt(@Valid @RequestBody ApiEnvelope<ReceiptArgs> request) {
        CallerInfo caller = requireCaller(request);
        String id = request.args().operationId();
        var record = tasks.receipt(caller.userId(), id);
        return record == null ? new Receipt(id, "unknown", null, null, null)
                : new Receipt(id, "committed", record.endpointCode(), record.targetId(), record.committedAt().toString());
    }

    @PostMapping("/create")
    @AgentEndpoint(code = "scheduled-task.create", name = "创建聊天定时任务",
            summary = "根据明确的用户指令，把一次性或 Cron 周期计划绑定到当前聊天。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE,
            requestType = CreateArgs.class, responseType = PlanResult.class)
    public PlanResult create(@Valid @RequestBody ApiEnvelope<CreateArgs> request) {
        CallerInfo caller = requireCaller(request);
        return tasks.withReceipt(caller,
                () -> PlanResult.of("已创建", tasks.create(caller.userId(), caller.interactiveSessionId(), request.args())), PlanResult::id);
    }

    @PostMapping("/update")
    @AgentEndpoint(code = "scheduled-task.update", name = "修改聊天定时任务",
            summary = "修改本人计划尚未生成的期次。已生成的期次继续使用当时的指令。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE,
            requestType = UpdateArgs.class, responseType = PlanResult.class)
    public PlanResult update(@Valid @RequestBody ApiEnvelope<UpdateArgs> request) {
        CallerInfo caller = requireCaller(request);
        return tasks.withReceipt(caller,
                () -> PlanResult.of("已更新", tasks.modify(caller.userId(), request.args().id(), request.args())), PlanResult::id);
    }

    @PostMapping("/delete")
    @AgentEndpoint(code = "scheduled-task.delete", name = "删除聊天定时任务",
            summary = "删除本人明确指定的计划并取消尚未开始的期次，已有聊天结果保留。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE,
            requestType = PlanId.class, responseType = OperationResult.class)
    public OperationResult delete(@Valid @RequestBody ApiEnvelope<PlanId> request) {
        CallerInfo caller = requireCaller(request);
        return tasks.withReceipt(caller, () -> {
            tasks.delete(caller.userId(), request.args().id());
            return new OperationResult("已删除计划，已有聊天结果保留", request.args().id());
        }, OperationResult::id);
    }

    @PostMapping("/resolve")
    @AgentEndpoint(code = "scheduled-task.resolve", name = "登记定时任务核实结论",
            summary = "用户明确表示已在业务侧核实结果且要求结案时，按执行编号登记其结论。",
            whenNotToUse = "查询计划、自动推测结果或重新执行原业务操作时",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE,
            requestType = ResolveArgs.class, responseType = OperationResult.class)
    public OperationResult resolve(@Valid @RequestBody ApiEnvelope<ResolveArgs> request) {
        CallerInfo caller = requireCaller(request);
        return tasks.withReceipt(caller, () -> {
            tasks.acknowledgeOutcome(caller.userId(), request.args().id(), request.args().note().strip());
            return new OperationResult("已记录本人核实结论并关闭本次执行", request.args().id());
        }, OperationResult::id);
    }

    private CallerInfo requireCaller(ApiEnvelope<?> request) {
        // 可信调用信息来自已验签的网关信封，业务参数里即使出现身份也不能用于鉴权。
        CallerInfo caller = request.caller();
        if (!"gateway".equals(http.getAttribute(RequestAttributes.CALLER_KEY_ID)) || caller.endpointCode() == null) {
            throw ApiException.forbidden();
        }
        var metadata = catalog.metadata(caller.endpointCode()).orElseThrow(ApiException::forbidden);
        // 当前会话由网关签入信封，Agent 再用共享会话目录校验归属。
        String session = caller.interactiveSessionId();
        if (!metadata.httpPath().equals(http.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
                || !metadata.httpMethod().equals(http.getMethod()) || !metadata.metadataVersion().equals(caller.metadataVersion())
                || !ScheduledTaskCapability.SKILL_CODE.equals(caller.skillCode())
                || session == null || session.isBlank() || !tasks.active(caller.userId())
                || !sessions.exists(caller.userId(), session)) {
            throw ApiException.forbidden();
        }
        if (request.args() == null) throw new ScheduledTasks.InvalidPlan("请提供接口参数对象 args，查询计划时传空对象");
        return caller;
    }

    @ExceptionHandler(ScheduledTasks.InvalidPlan.class)
    public ResponseEntity<Map<String, String>> invalidPlan(ScheduledTasks.InvalidPlan failure) {
        return invalidInput(failure.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> invalidFields(MethodArgumentNotValidException failure) {
        var hints = failure.getBindingResult().getFieldErrors().stream()
                .map(error -> error.getDefaultMessage()).distinct().sorted().toList();
        return invalidInput(String.join("。", hints));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Map<String, String>> invalidJson(HttpMessageNotReadableException failure) {
        if (failure.getCause() instanceof MismatchedInputException mismatch
                && mismatch.getPath().stream().anyMatch(field -> "paused".equals(field.getFieldName()))) {
            return invalidInput("暂停状态 paused 请使用 true 或 false");
        }
        return invalidInput("请按接口说明填写 args 参数对象并核对字段类型");
    }

    private static ResponseEntity<Map<String, String>> invalidInput(String hint) {
        return ResponseEntity.badRequest().body(Map.of("error", hint, "code", "SCHEDULED_INVALID_INPUT"));
    }

    public record NoArgs() {}
    public record ReceiptArgs(@NotBlank @Pattern(regexp = ScheduledTaskCapability.OPERATION_ID_PATTERN)
            @AgentField(description = "写操作工具回执中的 operationId", source = "call_interface.operationId") String operationId) {}
    public record Receipt(String operationId,
            @AgentField(description = "committed 表示管理动作已提交。unknown 表示当前无法核实，禁止自动重发。") String status,
            String endpointCode, String targetId, String committedAt) {}
    public record HistoryArgs(
            @Pattern(regexp = UUID_PATTERN, message = "请填写有效的计划编号 planId")
            @AgentField(description = "可选的计划编号。省略时查本人各计划的历史，包括已删除的计划") String planId,
            @Pattern(regexp = UUID_PATTERN, message = "请按上一页的 nextBeforeRunId 填写 beforeRunId")
            @AgentField(description = "继续读取时沿用上一页 nextBeforeRunId 和原 planId") String beforeRunId,
            @Min(value = 1, message = "每页至少读取 1 条") @Max(value = 50, message = "每页最多读取 50 条")
            @AgentField(description = "页大小，默认 20") Integer limit) {}

    public record History(List<ExecutionSummary> executions,
            @AgentField(description = "下一页游标。空值表示已到末尾") String nextBeforeRunId) {}

    public record ExecutionSummary(@AgentField(description = "执行编号，用于登记本人已核实的结论") String runId,
            String planId, String name, String sessionId, String turnId,
            @AgentField(description = "ISO 8601 计划执行时间，包含 UTC 偏移") String scheduledAt,
            String state, String reason,
            @AgentField(description = "期次生成时采用的计划修订，旧期次可能无记录") Long configRevision) {
        static ExecutionSummary from(ScheduledTaskMapper.HistoryEntry row) {
            return new ExecutionSummary(row.runId(), row.planId(), row.name(), row.sessionId(), row.turnId(),
                    row.scheduledAt().toString(), row.state(), row.reason(), row.configRevision());
        }
    }
    public record PlanId(@NotBlank(message = PLAN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = PLAN_ID_HINT)
            @AgentField(description = "从本人计划列表取得的 id") String id) {}
    public record ResolveArgs(@NotBlank(message = RUN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = RUN_ID_HINT)
            @AgentField(description = "本人待核实执行的 lastRunId") String id,
            @NotBlank(message = "请填写本人核实后的结论 note") @Size(max = 500, message = "核实结论 note 最多 {max} 字")
            @AgentField(description = "本人已核实的业务结果") String note) {}

    @AgentFieldChoice(fields = {"at", "cron"})
    public record CreateArgs(@NotBlank(message = "请填写任务名称 name") @Size(max = 120, message = NAME_LENGTH) String name,
            @NotBlank(message = "请填写到期时要执行的指令 instruction") @Size(max = 8000, message = INSTRUCTION_LENGTH)
            @AgentField(description = "到期时独立执行的完整指令") String instruction,
            @AgentField(description = "一次性 HH:mm 或 ISO 日期时间；与 cron 二选一") String at,
            @AgentField(description = "Spring 六字段 Cron（秒 分 时 日 月 周）") String cron,
            @AgentField(description = "时区，默认 Asia/Shanghai") String timezone,
            @Pattern(regexp = "latest|all", message = CATCH_UP_HINT)
            @AgentField(description = "错过多期时补最近一期或逐期补跑") String catchUp,
            Boolean paused) implements ScheduledTasks.PlanFields {}

    @AgentFieldChoice(fields = {"at", "cron"}, required = false)
    public record UpdateArgs(@NotBlank(message = PLAN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = PLAN_ID_HINT)
            @AgentField(description = "从本人计划列表取得的 id") String id,
            @Size(max = 120, message = NAME_LENGTH) String name, @Size(max = 8000, message = INSTRUCTION_LENGTH) String instruction,
            @AgentField(description = "一次性 HH:mm 或 ISO 日期时间；与 cron 二选一") String at,
            @AgentField(description = "Spring 六字段 Cron") String cron, String timezone,
            @Pattern(regexp = "latest|all", message = CATCH_UP_HINT) String catchUp, Boolean paused) implements ScheduledTasks.PlanFields {}

    public record Plans(List<PlanSummary> tasks) {
        public static Plans from(List<Map<String, Object>> rows) {
            return new Plans(rows.stream().map(PlanSummary::from).toList());
        }
    }

    public record PlanSummary(
            @AgentField(description = "计划编号，修改或删除计划时使用") String id,
            String name, String instruction, String sessionId, String timezone, String cron,
            String nextRunAt, boolean paused, String catchUp, long configRevision,
            @AgentField(description = "兼容旧技能。待核实执行优先，可能早于最近一期") String lastRunId,
            String lastState, String lastReason, String lastScheduledAt, String skippedFrom,
            @AgentField(description = "按计划时间排序最近的执行编号") String recentRunId, String recentState, String recentScheduledAt,
            @AgentField(description = "待核实执行的编号，登记核实结果时使用") String unresolvedRunId) {
        static PlanSummary from(Map<String, Object> row) {
            return new PlanSummary(value(row, "id"), value(row, "name"), value(row, "instruction"),
                    value(row, "sessionId"), value(row, "timezone"), value(row, "cron"), value(row, "nextRunAt"),
                    Boolean.TRUE.equals(row.get("paused")), value(row, "catchUp"),
                    ((Number) row.getOrDefault("configRevision", 1L)).longValue(), value(row, "lastRunId"),
                    value(row, "lastState"), value(row, "lastReason"), value(row, "lastScheduledAt"), value(row, "skippedFrom"),
                    value(row, "recentRunId"), value(row, "recentState"), value(row, "recentScheduledAt"), value(row, "unresolvedRunId"));
        }

        private static String value(Map<String, Object> row, String key) {
            Object value = row.get(key);
            return value instanceof java.util.Date date ? date.toInstant().toString() : java.util.Objects.toString(value, null);
        }
    }
    public record OperationResult(String message, String id) {}
    public record PlanResult(String message, String id, String name, String timezone, String nextRunAt,
            boolean paused, String catchUp, String instruction, String cron, long configRevision,
            @AgentField(description = "说明计划变更从何时生效") String effectiveScope) {
        static PlanResult of(String message, ScheduledTaskMapper.Task task) {
            return new PlanResult(message, task.id(), task.name(), task.timezone(),
                    task.next().atZoneSameInstant(ZoneId.of(task.timezone())).toString(),
                    task.paused(), task.catchUp(), task.instruction(), task.cron(), task.configRevision(),
                    "已生成的执行期次保留原指令及时间，新设置用于以后生成的期次");
        }
    }
}
