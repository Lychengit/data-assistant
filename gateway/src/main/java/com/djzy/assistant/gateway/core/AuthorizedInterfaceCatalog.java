package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRegistry;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptions;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptionsRequest;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.scheduled.ScheduledGatewayIdentity;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** 每次按当前授权关联代码元数据；缓存只保留服务元数据，不保存授权结果。 */
@Component
public final class AuthorizedInterfaceCatalog {
    private static final Logger log = LoggerFactory.getLogger(AuthorizedInterfaceCatalog.class);
    private final AuthorizationService authorization;
    private final ApiRegistry registry;
    private final InterfaceCatalogClient catalogs;
    private final ExecutorService readers = Executors.newVirtualThreadPerTaskExecutor();

    public AuthorizedInterfaceCatalog(AuthorizationService authorization, ApiRegistry registry, InterfaceCatalogClient catalogs) {
        this.authorization = authorization;
        this.registry = registry;
        this.catalogs = catalogs;
    }

    public Catalog accessible(UserContext user) {
        // 每轮先从授权表计算当前用户的候选。后续接口服务读取可以失败，授权结果始终实时计算。
        var grants = authorization.interfaceGrants(user.userId());
        Set<Long> visibleIds = grants.apiIds();
        Map<String, List<ApiDescriptor>> byService = new LinkedHashMap<>();
        for (ApiDescriptor api : registry.findByIds(visibleIds)) {
            if (api.enabled() && api.endpointCode() != null && visibleIds.contains(api.id())
                    && managementGrantAllows(user, api, grants)) {
                byService.computeIfAbsent(api.service(), ignored -> new ArrayList<>()).add(api);
            }
        }

        List<InterfaceMetadata> entries = new ArrayList<>();
        List<UnavailableEndpoint> unavailable = new ArrayList<>();
        Map<Long, String> availableCodes = new LinkedHashMap<>();
        Map<String, CompletableFuture<Map<ApiDescriptor, InterfaceMetadata>>> reads = new LinkedHashMap<>();
        // 并发读取各业务服务的代码目录，避免一个慢服务挡住所有健康目录。
        byService.forEach((service, apis) -> reads.put(service,
                CompletableFuture.supplyAsync(() -> serviceMetadata(apis), readers)));
        for (var service : reads.entrySet()) {
            Map<ApiDescriptor, InterfaceMetadata> verified = service.getValue().join();
            // 该服务目录取不到时，记录其候选接口暂不可用，其他已核验接口仍可供模型选择。
            for (ApiDescriptor api : byService.get(service.getKey())) {
                if (!verified.containsKey(api)) {
                    unavailable.add(new UnavailableEndpoint(api.endpointCode(), api.name()));
                }
            }
            verified.forEach((api, item) -> {
                entries.add(item);
                availableCodes.put(api.id(), item.code());
            });
        }
        Map<String, List<String>> bindings = new LinkedHashMap<>();
        grants.skillApiIds().forEach((skill, ids) -> {
            if (ScheduledGatewayIdentity.skillVisible(user, skill)) {
                // 系统接口只向其所属的管理技能开放，后台任务不获得管理入口。
                var feature = SystemFeature.forSkill(skill);
                List<String> codes = ids.stream().filter(availableCodes::containsKey).map(availableCodes::get)
                        .filter(code -> SystemFeature.forEndpoint(code) == feature)
                        .sorted().toList();
                if (feature == null || !codes.isEmpty()) {
                    bindings.put(skill, codes);
                }
            }
        });
        return new Catalog(Set.copyOf(bindings.keySet()), List.copyOf(entries), Map.copyOf(bindings),
                List.copyOf(unavailable), grants.features());
    }

    /** 管理界面可以查看登记接口的合同，不从这里授予调用权限。 */
    public Map<String, InterfaceMetadata> administrativeMetadata(UserContext user, List<String> codes) {
        if (!authorization.rolesOf(user.userId()).contains("admin")) return null;
        Map<String, InterfaceMetadata> result = new LinkedHashMap<>();
        var reads = codes.stream().distinct().map(registry::findByCode).flatMap(java.util.Optional::stream)
                .map(api -> CompletableFuture.supplyAsync(() -> {
                    try {
                        return metadataFor(api, catalogs.detail(api));
                    } catch (RuntimeException e) {
                        log.warn("业务接口详情暂不可用 service={} code={} type={}",
                                api.service(), api.endpointCode(), e.getClass().getSimpleName());
                        return null;
                    }
                }, readers)).toList();
        for (var read : reads) {
            var metadata = read.join();
            if (metadata != null) result.put(metadata.code(), metadata);
        }
        return result;
    }

    /** 技能详情只描述当前用户获得的已审核依赖，服务暂时不可用的接口保留状态。 */
    public List<SkillDependency> skillDependencies(UserContext user, String skillCode) {
        if (!ScheduledGatewayIdentity.skillVisible(user, skillCode)) return List.of();
        var grants = authorization.interfaceGrants(user.userId());
        Set<Long> bound = grants.skillApiIds().getOrDefault(skillCode, Set.of());
        if (bound.isEmpty()) return List.of();
        Map<String, List<ApiDescriptor>> byService = new LinkedHashMap<>();
        for (ApiDescriptor api : registry.findByIds(bound)) {
            if (api.endpointCode() == null || !bound.contains(api.id()) || !managementGrantAllows(user, api, grants)
                    || SystemFeature.forEndpoint(api.endpointCode()) != SystemFeature.forSkill(skillCode)) continue;
            byService.computeIfAbsent(api.service(), ignored -> new ArrayList<>()).add(api);
        }
        var reads = byService.values().stream().map(service -> CompletableFuture.supplyAsync(() -> {
            var enabled = service.stream().filter(ApiDescriptor::enabled).toList();
            var available = enabled.isEmpty() ? Map.<ApiDescriptor, InterfaceMetadata>of() : serviceMetadata(enabled);
            return service.stream().map(api -> {
                InterfaceMetadata item = available.get(api);
                return new SkillDependency(api.endpointCode(), api.name(), !api.enabled() ? "disabled" : item == null ? "unavailable" : "available",
                        api.kind().isWrite(), item == null ? null : item.confirmation().name());
            }).toList();
        }, readers)).toList();
        return reads.stream().flatMap(read -> read.join().stream())
                .sorted(java.util.Comparator.comparing(SkillDependency::endpointCode)).toList();
    }

    /** 功能授权与服务部署独立。管理接口没有可用实现时不向模型提供这项技能。 */
    public boolean hasAvailableManagementEndpoint(SystemFeature feature) {
        Set<Long> ids = authorization.runtimeApis(feature.skillCode());
        if (ids.isEmpty()) return false;
        List<ApiDescriptor> management = registry.findByIds(ids).stream()
                .filter(api -> api.enabled() && SystemFeature.SERVICE.equals(api.service())
                        && SystemFeature.forEndpoint(api.endpointCode()) == feature)
                .toList();
        if (management.isEmpty()) return false;
        return !serviceMetadata(management).isEmpty();
    }

    private Map<ApiDescriptor, InterfaceMetadata> serviceMetadata(List<ApiDescriptor> apis) {
        ApiDescriptor first = apis.getFirst();
        try {
            Map<String, InterfaceMetadata> snapshot = catalogs.summaries(first);
            Map<ApiDescriptor, InterfaceMetadata> verified = new LinkedHashMap<>();
            for (ApiDescriptor api : apis) {
                try {
                    InterfaceMetadata item = metadataFor(api, snapshot.get(api.endpointCode()));
                    if (item != null) verified.put(api, item);
                } catch (IllegalStateException e) {
                    log.warn("接口读写类型不一致 service={} code={}", api.service(), api.endpointCode());
                }
            }
            return verified;
        } catch (RuntimeException e) {
            log.warn("业务服务目录暂不可用 service={} type={}", first.service(), e.getClass().getSimpleName());
            return Map.of();
        }
    }

    @PreDestroy
    void stopReaders() {
        readers.shutdownNow();
    }

    /** 只加载指定接口所属服务的元数据；授权和启停状态每次重新读取。 */
    public InterfaceMetadata findAccessible(UserContext user, String endpointCode) {
        ApiDescriptor api = accessibleRegistration(user, endpointCode);
        return api == null ? null : metadataFor(api, catalogs.detail(api));
    }

    public Map<String, Object> fieldOptions(UserContext user, String endpointCode, FieldOptions options) {
        ApiDescriptor api = accessibleRegistration(user, endpointCode);
        if (api == null) return null;
        return catalogs.fieldOptions(api, new FieldOptionsRequest(endpointCode, user.userId(), options));
    }

    private ApiDescriptor accessibleRegistration(UserContext user, String endpointCode) {
        ApiDescriptor api = registry.findByCode(endpointCode).orElse(null);
        if (api == null || !api.enabled()) return null;
        if (SystemFeature.forEndpoint(endpointCode) != null) {
            if (!managementGrantAllows(user, api, authorization.interfaceGrants(user.userId()))) return null;
        } else if (!authorization.apiSet(user.userId()).contains(api.id())) return null;
        return api;
    }

    private static boolean managementGrantAllows(UserContext user, ApiDescriptor api,
            AuthorizationService.InterfaceGrants grants) {
        SystemFeature feature = SystemFeature.forEndpoint(api.endpointCode());
        return feature == null || (SystemFeature.SERVICE.equals(api.service()) && grants.features().contains(feature)
                && ScheduledGatewayIdentity.skillVisible(user, feature.skillCode())
                && grants.skillApiIds().getOrDefault(feature.skillCode(), Set.of()).contains(api.id()));
    }

    private InterfaceMetadata metadataFor(ApiDescriptor api, InterfaceMetadata item) {
        if (item == null || !api.service().equals(item.service()) || !api.endpointCode().equals(item.code())) return null;
        if (api.kind().isWrite() != item.write()) throw new IllegalStateException("接口读写类型不一致");
        return item;
    }

    public record UnavailableEndpoint(String endpointCode, String name) {}
    public record SkillDependency(String endpointCode, String name, String status, boolean write, String confirmation) {}
    public record Catalog(Set<String> skills, List<InterfaceMetadata> endpoints, Map<String, List<String>> skillEndpoints,
                          List<UnavailableEndpoint> unavailableEndpoints, Set<SystemFeature> features) {}
}
