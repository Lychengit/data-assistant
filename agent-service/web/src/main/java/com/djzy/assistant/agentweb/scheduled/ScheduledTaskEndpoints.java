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
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.web.RequestAttributes;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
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
            summary = "列出本人计划、下次时间、所属聊天和最近执行状态。", sideEffect = ApiKind.READ)
    public Plans list(@Valid @RequestBody ApiEnvelope<NoArgs> request) {
        CallerInfo caller = requireCaller(request);
        return new Plans(tasks.list(caller.userId()));
    }

    @PostMapping("/create")
    @AgentEndpoint(code = "scheduled-task.create", name = "创建聊天定时任务",
            summary = "根据明确的用户指令，把一次性或 Cron 周期计划绑定到当前聊天。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE)
    public PlanResult create(@Valid @RequestBody ApiEnvelope<CreateArgs> request) {
        CallerInfo caller = requireCaller(request);
        return PlanResult.of("已创建", tasks.create(caller.userId(), caller.interactiveSessionId(), request.args()));
    }

    @PostMapping("/update")
    @AgentEndpoint(code = "scheduled-task.update", name = "修改聊天定时任务",
            summary = "修改本人指定的计划，或通过 paused 暂停、恢复；仅提供需修改的字段。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE)
    public PlanResult update(@Valid @RequestBody ApiEnvelope<UpdateArgs> request) {
        CallerInfo caller = requireCaller(request);
        return PlanResult.of("已更新", tasks.modify(caller.userId(), request.args().id(), request.args()));
    }

    @PostMapping("/delete")
    @AgentEndpoint(code = "scheduled-task.delete", name = "删除聊天定时任务",
            summary = "删除本人明确指定的计划并取消尚未开始的期次，已有聊天结果保留。",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE)
    public OperationResult delete(@Valid @RequestBody ApiEnvelope<PlanId> request) {
        CallerInfo caller = requireCaller(request);
        tasks.delete(caller.userId(), request.args().id());
        return new OperationResult("已删除计划，已有聊天结果保留", request.args().id());
    }

    @PostMapping("/resolve")
    @AgentEndpoint(code = "scheduled-task.resolve", name = "登记定时任务核实结论",
            summary = "用户明确表示已在业务侧核实结果且要求结案时，按执行编号登记其结论。",
            whenNotToUse = "查询计划、自动推测结果或重新执行原业务操作时",
            sideEffect = ApiKind.WRITE, confirmation = ConfirmationPolicy.NONE)
    public OperationResult resolve(@Valid @RequestBody ApiEnvelope<ResolveArgs> request) {
        CallerInfo caller = requireCaller(request);
        tasks.acknowledgeOutcome(caller.userId(), request.args().id(), request.args().note().strip());
        return new OperationResult("已记录本人核实结论并关闭本次执行", request.args().id());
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
    public record PlanId(@NotBlank(message = PLAN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = PLAN_ID_HINT)
            @AgentField(description = "从本人计划列表取得的 id") String id) {}
    public record ResolveArgs(@NotBlank(message = RUN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = RUN_ID_HINT)
            @AgentField(description = "本人待核实执行的 lastRunId") String id,
            @NotBlank(message = "请填写本人核实后的结论 note") @Size(max = 500, message = "核实结论 note 最多 {max} 字")
            @AgentField(description = "本人已核实的业务结果") String note) {}

    public record CreateArgs(@NotBlank(message = "请填写任务名称 name") @Size(max = 120, message = NAME_LENGTH) String name,
            @NotBlank(message = "请填写到期时要执行的指令 instruction") @Size(max = 8000, message = INSTRUCTION_LENGTH)
            @AgentField(description = "到期时独立执行的完整指令") String instruction,
            @AgentField(description = "一次性 HH:mm 或 ISO 日期时间；与 cron 二选一") String at,
            @AgentField(description = "Spring 六字段 Cron（秒 分 时 日 月 周）") String cron,
            @AgentField(description = "时区，默认 Asia/Shanghai") String timezone,
            @Pattern(regexp = "latest|all", message = CATCH_UP_HINT)
            @AgentField(description = "错过多期时补最近一期或逐期补跑") String catchUp,
            Boolean paused) implements ScheduledTasks.PlanFields {}

    public record UpdateArgs(@NotBlank(message = PLAN_ID_HINT) @Pattern(regexp = UUID_PATTERN, message = PLAN_ID_HINT)
            @AgentField(description = "从本人计划列表取得的 id") String id,
            @Size(max = 120, message = NAME_LENGTH) String name, @Size(max = 8000, message = INSTRUCTION_LENGTH) String instruction,
            @AgentField(description = "一次性 HH:mm 或 ISO 日期时间；与 cron 二选一") String at,
            @AgentField(description = "Spring 六字段 Cron") String cron, String timezone,
            @Pattern(regexp = "latest|all", message = CATCH_UP_HINT) String catchUp, Boolean paused) implements ScheduledTasks.PlanFields {}

    public record Plans(List<Map<String, Object>> tasks) {}
    public record OperationResult(String message, String id) {}
    public record PlanResult(String message, String id, String name, String timezone, String nextRunAt,
            boolean paused, String catchUp, String instruction) {
        static PlanResult of(String message, ScheduledTaskMapper.Task task) {
            return new PlanResult(message, task.id(), task.name(), task.timezone(),
                    task.next().atZoneSameInstant(ZoneId.of(task.timezone())).toString(),
                    task.paused(), task.catchUp(), task.instruction());
        }
    }
}
