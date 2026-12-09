package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.endpoint.InternalCatalogController;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.persistence.RedisNonceStore;
import com.djzy.assistant.common.security.InMemoryNonceStore;
import com.djzy.assistant.common.security.NonceStore;
import com.djzy.assistant.common.security.ServiceVerifier;
import com.djzy.assistant.common.security.StaticSecretResolver;
import com.djzy.assistant.common.web.LoggingSecurityAuditLog;
import com.djzy.assistant.common.web.SecurityAuditLog;
import com.djzy.assistant.common.web.SignatureVerificationFilter;
import com.djzy.assistant.common.storage.s3.ObjectStorageConfig;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

@SpringBootApplication
@EnableScheduling
@Import({InternalCatalogController.class, ObjectStorageConfig.class})
public class KnowledgeApplication {
    public static void main(String[] args) { SpringApplication.run(KnowledgeApplication.class, args); }

    @Bean RegisteredRouteCatalog catalog(RequestMappingHandlerMapping mappings, JdbcTemplate jdbc) {
        return new RegisteredRouteCatalog(mappings, jdbc, "/knowledge", "knowledge-service");
    }
    @Bean NonceStore nonceStore(@Value("${knowledge-service.nonce-store:redis}") String type, StringRedisTemplate redis) {
        if ("redis".equals(type)) return new RedisNonceStore(redis);
        if ("memory".equals(type)) return new InMemoryNonceStore();
        throw new IllegalArgumentException("未知 nonce 存储");
    }
    @Bean ServiceVerifier verifier(@Value("${knowledge-service.allowed-callers.gateway}") String secret,
            @Value("${knowledge-service.management-secret:}") String managementSecret, NonceStore nonce) {
        if (secret == null || secret.isBlank()) throw new IllegalStateException("缺少网关验签密钥");
        var callers=new java.util.LinkedHashMap<String,String>();
        callers.put("gateway",secret);
        if (managementSecret!=null && !managementSecret.isBlank()) callers.put("management-service",managementSecret);
        return new ServiceVerifier(StaticSecretResolver.of(callers), nonce);
    }
    @Bean SecurityAuditLog securityAuditLog() { return new LoggingSecurityAuditLog("knowledge-service"); }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> businessFilter(ServiceVerifier verifier, SecurityAuditLog audit) {
        return filter(verifier, audit, "/knowledge/", "/knowledge/*", 10);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> catalogFilter(ServiceVerifier verifier, SecurityAuditLog audit) {
        return filter(verifier, audit, EndpointCatalogProtocol.PREFIX, EndpointCatalogProtocol.PREFIX + "*", 11);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> pageSourceFilter(
            @Value("${knowledge-service.pageindex-source-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("pageindex-service", secret);
        var verifier = new ServiceVerifier(StaticSecretResolver.of(callers), nonce);
        return filter(verifier, audit, "/internal/page-source", "/internal/page-source", 12);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> documentDeletionFilter(
            @Value("${knowledge-service.management-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("management-service", secret);
        return filter(new ServiceVerifier(StaticSecretResolver.of(callers), nonce), audit,
                "/internal/document-delete", "/internal/document-delete", 13);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> documentVersionFilter(
            @Value("${knowledge-service.management-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("management-service", secret);
        return filter(new ServiceVerifier(StaticSecretResolver.of(callers), nonce), audit,
                "/internal/document-version", "/internal/document-version", 14);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> documentReprocessFilter(
            @Value("${knowledge-service.management-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("management-service", secret);
        return filter(new ServiceVerifier(StaticSecretResolver.of(callers), nonce), audit,
                "/internal/document-reprocess", "/internal/document-reprocess", 15);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> directorySourceFilter(
            @Value("${knowledge-service.management-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("management-service", secret);
        return filter(new ServiceVerifier(StaticSecretResolver.of(callers), nonce), audit,
                "/internal/directory/", "/internal/directory/*", 16);
    }
    @Bean FilterRegistrationBean<SignatureVerificationFilter> documentManagementFilter(
            @Value("${knowledge-service.management-secret:}") String secret, NonceStore nonce, SecurityAuditLog audit) {
        var callers = new java.util.LinkedHashMap<String,String>();
        if (secret != null && !secret.isBlank()) callers.put("management-service", secret);
        return filter(new ServiceVerifier(StaticSecretResolver.of(callers), nonce), audit,
                "/internal/documents/", "/internal/documents/*", 17);
    }
    private FilterRegistrationBean<SignatureVerificationFilter> filter(ServiceVerifier verifier, SecurityAuditLog audit,
            String prefix, String pattern, int order) {
        var registration = new FilterRegistrationBean<>(new SignatureVerificationFilter(verifier, audit, "knowledge-service", prefix));
        registration.addUrlPatterns(pattern); registration.setOrder(Ordered.HIGHEST_PRECEDENCE + order); return registration;
    }
}
