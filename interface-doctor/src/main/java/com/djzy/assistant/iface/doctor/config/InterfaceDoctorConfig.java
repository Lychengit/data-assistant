package com.djzy.assistant.iface.doctor.config;

import com.djzy.assistant.common.audit.DataAccessAuditWriter;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.endpoint.InternalCatalogController;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import com.djzy.assistant.common.persistence.JdbcDataAccessAuditWriter;
import com.djzy.assistant.common.persistence.RedisNonceStore;
import com.djzy.assistant.common.security.InMemoryNonceStore;
import com.djzy.assistant.common.security.NonceStore;
import com.djzy.assistant.common.security.ServiceVerifier;
import com.djzy.assistant.common.security.StaticSecretResolver;
import com.djzy.assistant.common.storage.s3.ObjectStorageConfig;
import com.djzy.assistant.common.web.LoggingSecurityAuditLog;
import com.djzy.assistant.common.web.SecurityAuditLog;
import com.djzy.assistant.common.web.SignatureVerificationFilter;
import com.djzy.assistant.iface.doctor.repo.ArtifactRegistry;
import com.djzy.assistant.iface.doctor.repo.DoctorQueryExecutor;
import com.djzy.assistant.iface.doctor.repo.JdbcArtifactRegistry;
import com.djzy.assistant.iface.doctor.repo.JdbcDoctorQueryExecutor;
import com.djzy.assistant.iface.doctor.repo.JdbcMetricDictionary;
import com.djzy.assistant.iface.doctor.repo.MetricDictionary;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 接口服务装配：I1 验签（网关唯一调用方）、I3–I5 参数校验 + 参数化执行、I6 直写审计（§18.4.5 / §20.1）。
 *
 * <p>接口服务不重新计算角色授权、不回调网关、不解析登录令牌，业务代码使用网关验签后下发的 userId。
 * 启动时会读写接口身份表以登记新编码，不会自动创建角色或技能授权。
 *
 * <p>接口目录由 {@code RegisteredRouteCatalog} 从实际路由和注解生成；注册表只保存授权主体及启停状态，
 * 新编码自动登记但不会自动授权。
 */
@Configuration
@Import({ObjectStorageConfig.class, InternalCatalogController.class})
public class InterfaceDoctorConfig {
    @Bean
    public RegisteredRouteCatalog registeredRouteCatalog(RequestMappingHandlerMapping mappings, JdbcTemplate jdbc,
            DoctorInterfaceProperties properties, @Value("${spring.application.name}") String serviceName) {
        return new RegisteredRouteCatalog(mappings, jdbc, properties.getApiPrefix(), serviceName);
    }


    /**
     * §20.1.4-3：默认内存实现只适用于单实例；多副本必须显式选 interface-doctor.nonce-store=redis，
     * 否则防重放不完整——宁可直接拒绝启动，也不静默降级。
     */
    @Bean
    public NonceStore nonceStore(DoctorInterfaceProperties properties, ObjectProvider<StringRedisTemplate> redisProvider) {
        if ("redis".equalsIgnoreCase(properties.getNonceStore())) {
            StringRedisTemplate template = redisProvider.getIfAvailable();
            if (template == null) {
                throw new IllegalStateException(
                        "interface-doctor.nonce-store=redis 但容器中没有 StringRedisTemplate（§20.1.4）");
            }
            return new RedisNonceStore(template);
        }
        return new InMemoryNonceStore();
    }

    @Bean
    public ServiceVerifier serviceVerifier(DoctorInterfaceProperties properties, NonceStore nonceStore) {
        return new ServiceVerifier(StaticSecretResolver.of(properties.getAllowedCallers()), nonceStore);
    }

    @Bean
    public SecurityAuditLog securityAuditLog() {
        return new LoggingSecurityAuditLog("interface-doctor");
    }

    /**
     * I1：业务接口前缀下的全部请求先验签；失败统一 401，原因只进审计与告警（§20.1.4）。
     *
     * <p>范围取自 {@code interface-doctor.api-prefix}，而启动自检会拒绝任何落在该前缀之外的注册接口——
     * 所以"加了接口但忘了改这里的 urlPatterns"不会变成一个静默裸奔的端点，而是启动失败。
     */
    @Bean
    public FilterRegistrationBean<SignatureVerificationFilter> inboundSignatureFilter(
            ServiceVerifier serviceVerifier, SecurityAuditLog securityAuditLog, DoctorInterfaceProperties properties) {
        String prefix = properties.getApiPrefix();
        if ((prefix + "/").startsWith(EndpointCatalogProtocol.PREFIX)
                || EndpointCatalogProtocol.PREFIX.startsWith(prefix + "/")) {
            throw new IllegalStateException("业务接口前缀不能与内部目录前缀重叠");
        }
        FilterRegistrationBean<SignatureVerificationFilter> registration = new FilterRegistrationBean<>(
                new SignatureVerificationFilter(serviceVerifier, securityAuditLog, "interface-doctor", prefix + "/"));
        registration.addUrlPatterns(prefix + "/*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 10);
        registration.setName("inboundSignatureFilter");
        return registration;
    }

    /** 内部目录使用固定地址，独立验签并与业务路径分离。 */
    @Bean
    public FilterRegistrationBean<SignatureVerificationFilter> catalogSignatureFilter(
            ServiceVerifier verifier, SecurityAuditLog audit) {
        FilterRegistrationBean<SignatureVerificationFilter> registration = new FilterRegistrationBean<>(
                new SignatureVerificationFilter(verifier, audit, "interface-doctor", EndpointCatalogProtocol.PREFIX));
        registration.addUrlPatterns(EndpointCatalogProtocol.PREFIX + "*");
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 11);
        registration.setName("catalogSignatureFilter");
        return registration;
    }

    @Bean
    public MetricDictionary metricDictionary(DataSource dataSource) {
        return new JdbcMetricDictionary(dataSource);
    }

    @Bean
    public DoctorQueryExecutor doctorQueryExecutor(DataSource dataSource) {
        return new JdbcDoctorQueryExecutor(dataSource);
    }

    @Bean
    public DataAccessAuditWriter dataAccessAuditWriter(DataSource dataSource) {
        return new JdbcDataAccessAuditWriter(dataSource);
    }

    /**
     * 工件登记（W3）：导出文件写进对象存储之后，在这里留一条可查的记录。
     *
     * <p>对象存储本身由 {@link ObjectStorageConfig} 提供（provider=local 落本机目录，
     * provider=s3 落 MinIO / 云对象存储）——**接口服务也拿得到它**，因为「导出文件」这件事
     * 的产出方就是接口服务：谁来写、谁登记，才不会出现「文件在、记录不在」。
     */
    @Bean
    public ArtifactRegistry artifactRegistry(DataSource dataSource) {
        return new JdbcArtifactRegistry(dataSource);
    }
}
