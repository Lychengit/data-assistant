package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.session.SessionCatalog;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.persistence.JdbcPermissionRepository;
import com.djzy.assistant.common.web.RequestAttributes;
import jakarta.servlet.http.HttpServletRequest;
import javax.sql.DataSource;
import org.springframework.context.annotation.Conditional;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerMapping;

/** 仅接受网关为本人的交互聊天签发的管理调用。三项内置功能共用同一套入口检查。 */
@Component
@Conditional(AgentEndpointsEnabled.class)
public final class InteractiveFeatureGuard {
    private final RegisteredRouteCatalog catalog;
    private final HttpServletRequest http;
    private final SessionCatalog sessions;
    private final AuthorizationService authorization;

    public InteractiveFeatureGuard(RegisteredRouteCatalog catalog, HttpServletRequest http,
                                   SessionCatalog sessions, DataSource source) {
        this.catalog = catalog;
        this.http = http;
        this.sessions = sessions;
        this.authorization = new AuthorizationService(new JdbcPermissionRepository(source));
    }

    public CallerInfo require(ApiEnvelope<?> request, SystemFeature feature) {
        CallerInfo caller = request.caller();
        if (!"gateway".equals(http.getAttribute(RequestAttributes.CALLER_KEY_ID)) || caller == null
                || SystemFeature.forEndpoint(caller.endpointCode()) != feature
                || !feature.skillCode().equals(caller.skillCode())) throw ApiException.forbidden();
        var metadata = catalog.metadata(caller.endpointCode()).orElseThrow(ApiException::forbidden);
        String session = caller.interactiveSessionId();
        if (!metadata.httpPath().equals(http.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE))
                || !metadata.httpMethod().equals(http.getMethod()) || !metadata.metadataVersion().equals(caller.metadataVersion())
                || session == null || session.isBlank() || !authorization.hasFeature(caller.userId(), feature)
                || !sessions.exists(caller.userId(), session)) throw ApiException.forbidden();
        if (request.args() == null) throw ApiException.badRequest("请提供接口参数对象 args，空查询传空对象");
        return caller;
    }
}
