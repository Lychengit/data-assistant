package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.persistence.JdbcApiRegistry;
import com.djzy.assistant.common.persistence.JdbcPermissionRepository;
import com.djzy.assistant.common.web.auth.CurrentUser;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 本人在网页中管理计划，复用聊天计划的授权与业务规则。 */
@RestController
@RequestMapping("/v1/agent/my-plans")
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
public final class MyPlansController {
    private final ScheduledTasks tasks;
    private final ScheduledTaskMapper mapper;
    private final JdbcApiRegistry apis;
    private final AuthorizationService authorization;
    private final RegisteredRouteCatalog routes;

    public MyPlansController(ScheduledTasks tasks, ScheduledTaskMapper mapper, RegisteredRouteCatalog routes, DataSource data) {
        this.tasks = tasks;
        this.mapper = mapper;
        this.routes = routes;
        this.apis = new JdbcApiRegistry(data);
        this.authorization = new AuthorizationService(new JdbcPermissionRepository(data));
    }

    @GetMapping
    public ScheduledTaskEndpoints.Plans list(@CurrentUser String login) {
        long ownerId = require(login, "list", false);
        return ScheduledTaskEndpoints.Plans.from(tasks.list(ownerId));
    }

    @GetMapping("/{id}/history")
    public List<Map<String, Object>> history(@CurrentUser String login, @PathVariable UUID id) {
        long ownerId = require(login, "history", false);
        return mapper.planHistory(ownerId, id.toString());
    }

    @PutMapping
    public ScheduledTaskEndpoints.PlanResult update(@CurrentUser String login, @Valid @RequestBody ScheduledTaskEndpoints.UpdateArgs input) {
        long ownerId = require(login, "update", true);
        return ScheduledTaskEndpoints.PlanResult.of("已更新", tasks.modify(ownerId, input.id(), input));
    }

    @PostMapping("/preview")
    public ScheduledTaskEndpoints.PlanResult preview(@CurrentUser String login, @Valid @RequestBody ScheduledTaskEndpoints.UpdateArgs input) {
        long ownerId = require(login, "update", true);
        return ScheduledTaskEndpoints.PlanResult.of("预览", tasks.preview(ownerId, input.id(), input));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@CurrentUser String login, @PathVariable UUID id) {
        long ownerId = require(login, "delete", true);
        tasks.delete(ownerId, id.toString());
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(ScheduledTasks.InvalidPlan.class)
    public ResponseEntity<Map<String, String>> invalid(ScheduledTasks.InvalidPlan failure) {
        return ResponseEntity.badRequest().body(Map.of("error", failure.getMessage(), "code", "SCHEDULED_INVALID_INPUT"));
    }

    private long require(String login, String operation, boolean write) {
        long ownerId = tasks.ownerId(login, null);
        String code = "scheduled-task." + operation;
        var api = apis.findByCode(code).orElseThrow(ApiException::forbidden);
        var route = routes.metadata(code).orElseThrow(ApiException::forbidden);
        // 网页只执行明确免二次确认的操作。网关仍独立复核来自聊天的调用。
        if (!tasks.active(ownerId) || !api.enabled() || !ScheduledTaskCapability.SERVICE.equals(api.service())
                || (write && (!route.write() || route.confirmation() != ConfirmationPolicy.NONE))
                || !authorization.decideApiCall(login, api.id(), ScheduledTaskCapability.SKILL_CODE).allowed()) {
            throw ApiException.forbidden();
        }
        return ownerId;
    }
}
