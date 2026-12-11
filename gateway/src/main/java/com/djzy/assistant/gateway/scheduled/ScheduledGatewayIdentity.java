package com.djzy.assistant.gateway.scheduled;

import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.identity.UserStatusPort;
import com.djzy.assistant.common.security.Hmac;
import com.djzy.assistant.common.web.RequestAttributes;
import com.djzy.assistant.common.web.RequestTracing;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.common.web.auth.UserContextResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;

/** Background identity applies only to the existing Agent tool surface. */
public final class ScheduledGatewayIdentity implements UserContextResolver {
    public static final String EXECUTION = "scheduledExecution";
    public static final String INTERACTIVE_AGENT = "interactiveAgentCaller";
    private static final String CALL = "/v1/gateway/endpoint-call";
    private static final Set<String> READS = Set.of(
            "/v1/permission/catalog", "/v1/permission/skill-definitions");
    private static final Set<String> LOOKUPS = Set.of(
            "/v1/permission/endpoint/resolve", "/v1/permission/skill-definitions/resolve",
            "/v1/permission/skill-definitions/attachment/resolve");
    private final UserContextResolver login;
    private final UserStatusPort users;
    private final ObjectProvider<ScheduledGatewayMapper> mapperProvider;
    private final String agentKey;

    public ScheduledGatewayIdentity(UserContextResolver login, UserStatusPort users,
                                    ObjectProvider<ScheduledGatewayMapper> mapperProvider, String agentKey) {
        this.login = login;
        this.users = users;
        this.mapperProvider = mapperProvider;
        this.agentKey = agentKey;
    }

    @Override
    public Optional<UserContext> resolve(HttpServletRequest request) {
        // 同时检查凭据类型和调度标记，防止同一请求混用登录凭据与执行凭据。
        var authorizations = java.util.Collections.list(request.getHeaders("Authorization"));
        String authorization = authorizations.size() == 1 ? authorizations.getFirst() : "";
        String runId = single(request, "scheduledRun");
        String attemptText = single(request, "scheduledAttempt");
        if (authorizations.size() > 1) return Optional.empty();
        if (!authorization.startsWith("Scheduled ")) {
            if (request.getParameterMap().containsKey("scheduledRun") || request.getParameterMap().containsKey("scheduledAttempt"))
                return Optional.empty();
            Optional<UserContext> user = login.resolve(request);
            if (user.isPresent() && agentKey.equals(request.getAttribute(RequestAttributes.CALLER_KEY_ID))) {
                request.setAttribute(INTERACTIVE_AGENT, Boolean.TRUE);
            }
            return user;
        }
        String proof = authorization.substring("Scheduled ".length());
        if (!agentKey.equals(request.getAttribute(RequestAttributes.CALLER_KEY_ID))
                || runId == null || !runId.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || attemptText == null || !attemptText.matches("[1-9][0-9]{0,8}")
                || !proof.matches("[A-Za-z0-9_-]{43}")) return Optional.empty();
        String path = request.getRequestURI();
        // 后台在加载目录或执行工具时，仅能使用已登记的子路径与 HTTP 方法。
        boolean preparation = "GET".equals(request.getMethod()) && READS.contains(path);
        if (!preparation && !("POST".equals(request.getMethod()) && (LOOKUPS.contains(path) || CALL.equals(path))))
            return Optional.empty();
        ScheduledGatewayMapper mapper = mapperProvider.getIfAvailable();
        if (mapper == null) return Optional.empty();
        int attempt = Integer.parseInt(attemptText);
        // 按领取批次读取数据库授权状态。旧批次或过期执行即使持有原凭据也无法继续。
        var access = mapper.access(runId, attempt, preparation);
        if (access == null || !Hmac.constantTimeEquals(Hmac.sha256Hex(proof.getBytes(StandardCharsets.UTF_8)), access.proofHash())
                || !users.isActive(access.owner())) return Optional.empty();
        request.setAttribute(EXECUTION, new Execution(runId, attempt, access.session(), mapper));
        return Optional.of(UserContext.of(access.owner()).withTraceId(RequestTracing.traceId(request)));
    }

    private static String single(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values != null && values.length == 1 ? values[0] : null;
    }

    /** 定时轮次只携带本次执行凭据，管理计划的技能仅对登录用户开放。 */
    public static boolean skillVisible(UserContext user, String skillCode) {
        return !ScheduledTaskCapability.SKILL_CODE.equals(skillCode) || user.bearerToken() != null;
    }

    public record Execution(String id, int attempt, String session, ScheduledGatewayMapper mapper) {
        public boolean beginWrite() { return mapper.beginWrite(id, attempt) == 1; }
        public void endWrite(boolean uncertain) { mapper.endWrite(id, attempt, uncertain); }
    }
}
