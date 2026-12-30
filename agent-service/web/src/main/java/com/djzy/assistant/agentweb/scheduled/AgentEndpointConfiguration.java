package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.session.ProactiveMessageController;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.endpoint.InternalCatalogController;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.persistence.RedisNonceStore;
import com.djzy.assistant.common.security.ServiceVerifier;
import com.djzy.assistant.common.security.StaticSecretResolver;
import com.djzy.assistant.common.web.LoggingSecurityAuditLog;
import com.djzy.assistant.common.web.SignatureVerificationFilter;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Conditional;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@Configuration(proxyBeanMethods = false)
@Conditional(AgentEndpointsEnabled.class)
@Import(InternalCatalogController.class)
class AgentEndpointConfiguration {
    private static final List<String> PREFIXES = java.util.Arrays.stream(SystemFeature.values())
            .map(SystemFeature::path).toList();

    @Bean
    RegisteredRouteCatalog agentEndpointCatalog(RequestMappingHandlerMapping mappings, DataSource dataSource) {
        return new RegisteredRouteCatalog(mappings, dataSource, PREFIXES, SystemFeature.SERVICE,
                List.of("/v1/agent", ProactiveMessageController.PATH));
    }

    @Bean
    FilterRegistrationBean<SignatureVerificationFilter> agentGatewayFilter(
            @Value("${agent-service.inbound-gateway-secret:}") String gatewaySecret,
            StringRedisTemplate redis) {
        if (gatewaySecret.isBlank()) {
            throw new IllegalStateException("启用内置技能需要配置 AGENT_INBOUND_GATEWAY_SECRET");
        }
        var verifier = new ServiceVerifier(StaticSecretResolver.of(Map.of("gateway", gatewaySecret)),
                new RedisNonceStore(redis));
        String service = SystemFeature.SERVICE;
        var filter = new SignatureVerificationFilter(verifier, new LoggingSecurityAuditLog(service), service, "");
        var registration = new FilterRegistrationBean<>(filter);
        PREFIXES.forEach(prefix -> registration.addUrlPatterns(prefix + "/*"));
        registration.addUrlPatterns(EndpointCatalogProtocol.SUMMARIES_PATH, EndpointCatalogProtocol.DETAILS_PATH + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
