package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.common.persistence.RedisNonceStore;
import com.djzy.assistant.common.security.ServiceVerifier;
import com.djzy.assistant.common.security.StaticSecretResolver;
import com.djzy.assistant.common.web.LoggingSecurityAuditLog;
import com.djzy.assistant.common.web.SignatureVerificationFilter;
import java.util.LinkedHashMap;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;

/** 内部接口始终验签；未配置调用方时拒绝所有请求。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ProactiveMessageApiConfig.Callers.class)
public class ProactiveMessageApiConfig {
    @ConfigurationProperties(prefix = "agent-service.proactive-message")
    public static class Callers {
        private Map<String, String> allowedCallers = new LinkedHashMap<>();
        public Map<String, String> getAllowedCallers() { return allowedCallers; }
        public void setAllowedCallers(Map<String, String> allowedCallers) { this.allowedCallers = allowedCallers; }
    }

    @Bean
    FilterRegistrationBean<SignatureVerificationFilter> proactiveMessageSignatureFilter(
            Callers properties, StringRedisTemplate redis) {
        Map<String, String> callers = new LinkedHashMap<>();
        if (properties.getAllowedCallers() != null) properties.getAllowedCallers().forEach((key, value) -> {
            if (key == null || key.isBlank() || key.length() > 128 || value == null || value.isBlank())
                throw new IllegalStateException("主动消息调用方或密钥配置无效");
            callers.put(key, value);
        });
        var verifier = new ServiceVerifier(StaticSecretResolver.of(callers), new RedisNonceStore(redis));
        var filter = new SignatureVerificationFilter(verifier, new LoggingSecurityAuditLog("agent-service"),
                "agent-service", ProactiveMessageController.PATH);
        var registration = new FilterRegistrationBean<>(filter);
        registration.addUrlPatterns(ProactiveMessageController.PATH, ProactiveMessageController.PATH + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        return registration;
    }
}
