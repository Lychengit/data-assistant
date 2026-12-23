package com.djzy.assistant.gateway.web;

import com.djzy.assistant.common.api.EndpointOutcome;

import com.djzy.assistant.gateway.scheduled.ScheduledGatewayIdentity;
import org.springframework.web.bind.annotation.RequestAttribute;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiRegistry;
import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.confirm.ConfirmStore;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.permission.ApiCallDecision;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.core.CircuitBreakerRegistry;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import com.djzy.assistant.gateway.core.InterfaceMetadata;
import com.djzy.assistant.gateway.core.DownstreamClient;
import com.djzy.assistant.gateway.core.DownstreamResponse;
import com.djzy.assistant.gateway.core.DownstreamUnavailableException;
import com.djzy.assistant.gateway.core.RedisUserRateLimiter;
import com.djzy.assistant.gateway.core.UserRateLimiter;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * 网关数据调用入口：G4 限额 → G2′ 路由解析 → G3 判定 → G2 转发（§18.4.2）。
 *
 * <p>本方法只剩业务主流程，三件与业务无关的事都已经挪走：
 * <ul>
 *   <li><b>G1 身份解析</b> → {@link com.djzy.assistant.common.web.auth.UserContextInterceptor}
 *       （验不过的请求根本进不到这里，所以本方法只取 userId 用，§20.1.6-5）；</li>
 *   <li><b>G5 审计记账</b> → {@link PermissionAuditAspect}：这里只调 {@code audit.allow()} /
 *       {@code audit.deny(原因)} 下结论，怎么落库不归它管；</li>
 *   <li><b>限速计数、熔断状态</b> → 各自组件，这里只问一句「还行不行」。</li>
 * </ul>
 *
 * <p>入口以接口编码解析授权行，从代码元数据取得内部路由，并实时检查用户授权。
 */
@RestController
public class GatewayDataController {

    private static final Logger log = LoggerFactory.getLogger(GatewayDataController.class);

    private final ApiRegistry apiRegistry;
    private final AuthorizationService authorizationService;
    private final ConfirmStore confirmStore;
    private final UserRateLimiter rateLimiter;
    private final CircuitBreakerRegistry breakers;
    private final DownstreamClient downstream;
    private final AuthorizedInterfaceCatalog endpointCatalog;

    public GatewayDataController(
            ApiRegistry apiRegistry,
            AuthorizationService authorizationService,
            ConfirmStore confirmStore,
            UserRateLimiter rateLimiter,
            CircuitBreakerRegistry breakers,
            DownstreamClient downstream,
            AuthorizedInterfaceCatalog endpointCatalog) {
        this.apiRegistry = apiRegistry;
        this.authorizationService = authorizationService;
        this.confirmStore = confirmStore;
        this.rateLimiter = rateLimiter;
        this.breakers = breakers;
        this.downstream = downstream;
        this.endpointCatalog = endpointCatalog;
    }

    /** 按 code 解析接口并复核当前授权，确认策略来自业务服务的代码元数据。 */
    @PermissionAudited
    @PostMapping(path = "/v1/gateway/endpoint-call", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<String> endpointCall(
            @RequestBody(required = false) CodeCallRequest request,
            @CurrentUser UserContext userContext, PermissionAuditRecorder audit,
            @RequestAttribute(name = ScheduledGatewayIdentity.EXECUTION, required = false)
            ScheduledGatewayIdentity.Execution scheduled,
            @RequestAttribute(name = ScheduledGatewayIdentity.INTERACTIVE_AGENT, required = false)
            Boolean interactiveAgent,
            @org.springframework.web.bind.annotation.RequestParam(name = "analysis", defaultValue = "false")
            boolean analysis, jakarta.servlet.http.HttpServletResponse servlet) {
        if (request == null || isBlank(request.endpointCode()) || isBlank(request.requestId())
                || !request.endpointCode().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            audit.deny("ENDPOINT_CODE_INVALID");
            return error(HttpStatus.BAD_REQUEST, UnifiedErrors.NOT_FOUND_OR_FORBIDDEN);
        }
        // 两侧都要匹配，普通技能不能越权管理系统功能，内置技能也不能冒充业务授权。
        var feature = SystemFeature.forEndpoint(request.endpointCode());
        if (feature != SystemFeature.forSkill(request.skillCode())
                || (feature != null && (!Boolean.TRUE.equals(interactiveAgent) || scheduled != null
                        || isBlank(request.sessionId())))) {
            audit.deny("INTERACTIVE_SKILL_REQUIRED");
            return error(HttpStatus.FORBIDDEN, UnifiedErrors.FORBIDDEN);
        }
        // 下游路由和确认规则由已授权的接口元数据提供，调用方只选择接口编码。
        InterfaceMetadata metadata;
        try {
            metadata = endpointCatalog.findAccessible(userContext, request.endpointCode());
        } catch (DataAccessException e) {
            audit.deny("AUTHORIZATION_UNAVAILABLE");
            throw e;
        } catch (RuntimeException e) {
            audit.deny("ENDPOINT_CATALOG_UNAVAILABLE");
            return notSent(HttpStatus.SERVICE_UNAVAILABLE, UnifiedErrors.SERVICE_UNAVAILABLE);
        }
        if (metadata == null) {
            audit.deny("ENDPOINT_NOT_FOUND_OR_FORBIDDEN");
            return error(HttpStatus.NOT_FOUND, UnifiedErrors.NOT_FOUND_OR_FORBIDDEN);
        }
        // 使用已鉴权的代码元数据，并再次实时复核授权主体和技能权限。
        ApiDescriptor registered = apiRegistry.findByCode(metadata.code()).orElse(null);
        if (registered == null || !registered.enabled() || !registered.service().equals(metadata.service())
                || registered.kind().isWrite() != metadata.write()) {
            audit.deny("ENDPOINT_REGISTRATION_CHANGED");
            return error(HttpStatus.NOT_FOUND, UnifiedErrors.NOT_FOUND_OR_FORBIDDEN);
        }
        ApiDescriptor target = new ApiDescriptor(registered.id(), registered.name(), metadata.service(),
                metadata.httpMethod(), metadata.httpPath(), registered.kind(), registered.enabled(), metadata.code());
        // 后台凭据绑定原会话。请求中的会话与领取记录不一致时立即阻断。
        if (scheduled != null && !scheduled.session().equals(request.sessionId())) {
            audit.deny("SCHEDULED_SESSION_MISMATCH");
            return error(HttpStatus.FORBIDDEN, UnifiedErrors.FORBIDDEN);
        }
        if (analysis && (!metadata.analysisSource() || metadata.write() || request.skillCode() != null
                || isBlank(request.expectedMetadataVersion()) || request.deadlineEpochMs() == null
                || (scheduled == null && !Boolean.TRUE.equals(interactiveAgent)))) {
            audit.deny("ANALYSIS_SOURCE_REQUIRED");
            return error(HttpStatus.FORBIDDEN, UnifiedErrors.FORBIDDEN);
        }
        return performCall(request, userContext, audit, metadata, target, scheduled, analysis ? servlet : null);
    }

    public record CodeCallRequest(String endpointCode, String skillCode, String requestId, Map<String, Object> args,
            String sessionId, String confirmId, String expectedMetadataVersion, Long deadlineEpochMs) {
        public CodeCallRequest(String endpointCode, String skillCode, String requestId, Map<String, Object> args,
                String sessionId, String confirmId) {
            this(endpointCode, skillCode, requestId, args, sessionId, confirmId, null, null);
        }
        public CodeCallRequest(String endpointCode, String skillCode, String requestId, Map<String, Object> args,
                String sessionId, String confirmId, String expectedMetadataVersion) {
            this(endpointCode, skillCode, requestId, args, sessionId, confirmId, expectedMetadataVersion, null);
        }
    }

    private ResponseEntity<String> performCall(CodeCallRequest request, UserContext userContext,
            PermissionAuditRecorder audit, InterfaceMetadata metadata, ApiDescriptor descriptor,
            ScheduledGatewayIdentity.Execution scheduled, jakarta.servlet.http.HttpServletResponse stream) {
        String userId = userContext.userId();
        String endpointCode = metadata.code();

        // G4：用户级限速（计数放在共享存储里，多副本才同一口径，§2.3）
        boolean withinQuota;
        try {
            withinQuota = rateLimiter.tryAcquire(userId);
        } catch (RedisUserRateLimiter.UserRateLimitUnavailableException e) {
            // 计数存储不可用 = 算不出配额。不静默放行（等于把限速整条丢掉），也不退化成「本实例自己数」，
            // 如实报服务不可用——调用方看到的应当是 503，而不是「你太快了」。
            log.error("用户限速计数不可用，拒绝放行：userId={}", userId, e);
            return notSent(HttpStatus.SERVICE_UNAVAILABLE, UnifiedErrors.SERVICE_UNAVAILABLE);
        }
        if (!withinQuota) {
            return error(HttpStatus.TOO_MANY_REQUESTS, UnifiedErrors.RATE_LIMITED);
        }

        if (!descriptor.enabled()) {
            audit.deny("API_DISABLED");
            return error(HttpStatus.NOT_FOUND, UnifiedErrors.NOT_FOUND_OR_FORBIDDEN);
        }

        // G3：权限判定（唯一判定点，§4.8 节点 E）——比对的键是注册行 id，不是任何可读编码
        ApiCallDecision decision;
        try {
            decision = authorizationService.decideApiCall(userId, descriptor.id(), request.skillCode());
        } catch (DataAccessException e) {
            audit.deny("AUTHORIZATION_UNAVAILABLE");
            throw e;
        }
        if (!decision.allowed()) {
            audit.deny(decision.reason());
            return error(HttpStatus.FORBIDDEN, UnifiedErrors.FORBIDDEN);
        }

        if (!isBlank(request.expectedMetadataVersion()) && !metadata.metadataVersion().equals(request.expectedMetadataVersion())) {
            audit.deny("ENDPOINT_CONTRACT_CHANGED");
            // 详情变更时先引导刷新，确认还未消费，请求也未送往业务服务。
            return ResponseEntity.status(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
                    .header(EndpointOutcome.HEADER, EndpointOutcome.NOT_SENT.name())
                    .body("{\"code\":\"ENDPOINT_CONTRACT_CHANGED\",\"error\":\"接口说明已更新，请重新读取详情后填写参数\"}");
        }

        if (request.deadlineEpochMs() != null && request.deadlineEpochMs() - System.currentTimeMillis() <= 200) {
            audit.deny("CALL_BUDGET_EXPIRED");
            return notSent(HttpStatus.REQUEST_TIMEOUT, "本次调用的剩余时间不足");
        }

        // G4：熔断（按接口隔离，不是按服务——一个接口拖垮整个服务的转发没有道理）
        CircuitBreakerRegistry.Breaker breaker = breakers.forKey(descriptor.route().toString());
        if (!breaker.allowRequest()) {
            audit.deny("CIRCUIT_OPEN");
            return notSent(HttpStatus.SERVICE_UNAVAILABLE, UnifiedErrors.SERVICE_UNAVAILABLE);
        }

        // 只在授权及熔断检查通过后消费凭据，避免无权或不可执行的请求浪费确认。
        String verifiedConfirmId = null;
        if (metadata.confirmation().requiresConfirmation(descriptor.kind().isWrite())) {
            if (isBlank(request.confirmId()) || !confirmStore.consumeForEndpoint(request.confirmId(), userId, request.sessionId(), endpointCode)) {
                audit.deny("CONFIRM_REQUIRED");
                return error(HttpStatus.FORBIDDEN, UnifiedErrors.FORBIDDEN);
            }
            verifiedConfirmId = request.confirmId();
        }

        // 转发后台写请求前记录写入已开始。这样失联恢复时能识别未拿到回执的副作用。
        boolean trackedWrite = scheduled != null && descriptor.kind().isWrite();
        if (trackedWrite && !scheduled.beginWrite()) {
            audit.deny("SCHEDULED_WRITE_NOT_AVAILABLE");
            return notSent(HttpStatus.CONFLICT, UnifiedErrors.SERVICE_UNAVAILABLE);
        }

        // G5：放行也记账（谁 / 哪个接口 / 什么时候）
        audit.allow();

        String requestId = request.requestId();
        String traceId = userContext.traceId() == null ? requestId : userContext.traceId();
        CallerInfo caller = new CallerInfo(userId, requestId, traceId, request.skillCode(), verifiedConfirmId,
                endpointCode, metadata.metadataVersion(),
                SystemFeature.forEndpoint(endpointCode) != null ? request.sessionId() : null);
        // 网关装入可信用户信息和模型提交的业务参数，下游可据此应用本业务的数据范围。
        ApiEnvelope<Map<String, Object>> envelope = new ApiEnvelope<>(caller, request.args());
        boolean uncertain = true;
        try {
            DownstreamResponse response;
            if (stream != null) {
                try {
                    stream.setContentType(MediaType.APPLICATION_OCTET_STREAM_VALUE);
                    response = downstream.stream(envelope, descriptor, request.deadlineEpochMs(), stream.getOutputStream());
                } catch (java.io.IOException e) {
                    throw new DownstreamUnavailableException(false, "分片输出失败", e);
                }
            } else {
                response = request.deadlineEpochMs() == null ? downstream.send(envelope, descriptor)
                        : downstream.send(envelope, descriptor, request.deadlineEpochMs());
            }
            // 收到 5xx 也可能已发生业务写入，保留待核实状态。
            uncertain = response.status() == 408 || response.status() >= 500;
            if (HttpStatusCode.valueOf(response.status()).is5xxServerError()) {
                breaker.recordFailure();
            } else {
                breaker.recordSuccess();
            }
            if (stream != null && response.isSuccess()) return null;
            int status = response.isSuccess() ? HttpStatus.OK.value() : response.status();
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header(EndpointOutcome.HEADER, (uncertain ? EndpointOutcome.UNKNOWN
                            : response.isSuccess() ? EndpointOutcome.COMPLETED : EndpointOutcome.REJECTED).name())
                    .body(response.body());
        } catch (DownstreamUnavailableException e) {
            breaker.recordFailure();
            audit.deny(e.isTimeout() ? "DOWNSTREAM_TIMEOUT" : "DOWNSTREAM_UNAVAILABLE");
            log.warn("接口服务不可用 endpointCode={} timeout={} message={}", endpointCode, e.isTimeout(), e.getMessage());
            if (stream != null) {
                if (stream.isCommitted()) return null; // 已发出的不完整帧会被调用方丢弃。
                stream.resetBuffer();
            }
            uncertain = !e.wasNotSent();
            return problem(
                    e.isTimeout() ? HttpStatus.GATEWAY_TIMEOUT : HttpStatus.BAD_GATEWAY,
                    UnifiedErrors.SERVICE_UNAVAILABLE, uncertain ? EndpointOutcome.UNKNOWN : EndpointOutcome.NOT_SENT);
        } finally {
            if (trackedWrite) scheduled.endWrite(uncertain);
        }
    }

    private static ResponseEntity<String> error(HttpStatus status, String message) {
        return problem(status, message, EndpointOutcome.REJECTED);
    }

    private static ResponseEntity<String> notSent(HttpStatus status, String message) {
        return problem(status, message, EndpointOutcome.NOT_SENT);
    }

    private static ResponseEntity<String> problem(HttpStatus status, String message, EndpointOutcome outcome) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .header(EndpointOutcome.HEADER, outcome.name())
                .body("{\"error\":\"" + message + "\"}");
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
