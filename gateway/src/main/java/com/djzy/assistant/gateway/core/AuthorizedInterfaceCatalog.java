package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRegistry;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.UserContext;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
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
        Set<Long> directIds = authorization.apiSet(user.userId());
        Set<String> skills = authorization.viewableSkills(user.userId());
        Map<String, Set<Long>> skillGrants = new LinkedHashMap<>();
        var visibleIds = new LinkedHashSet<>(directIds);
        for (String skill : skills) {
            Set<Long> ids = authorization.runtimeApis(skill);
            skillGrants.put(skill, ids);
            visibleIds.addAll(ids);
        }
        Map<String, List<ApiDescriptor>> byService = new LinkedHashMap<>();
        for (ApiDescriptor api : registry.findByIds(visibleIds)) {
            if (api.enabled() && api.endpointCode() != null && visibleIds.contains(api.id())) {
                byService.computeIfAbsent(api.service(), ignored -> new ArrayList<>()).add(api);
            }
        }

        List<Entry> entries = new ArrayList<>();
        List<UnavailableEndpoint> unavailable = new ArrayList<>();
        Map<Long, String> availableCodes = new LinkedHashMap<>();
        Map<String, CompletableFuture<Map<ApiDescriptor, InterfaceMetadata>>> reads = new LinkedHashMap<>();
        byService.forEach((service, apis) -> reads.put(service,
                CompletableFuture.supplyAsync(() -> serviceMetadata(apis), readers)));
        for (var service : reads.entrySet()) {
            Map<ApiDescriptor, InterfaceMetadata> verified = service.getValue().join();
            if (verified == null) {
                for (ApiDescriptor api : byService.get(service.getKey())) {
                    unavailable.add(new UnavailableEndpoint(api.endpointCode(), api.name()));
                }
                continue;
            }
            verified.forEach((api, item) -> {
                entries.add(new Entry(item, directIds.contains(api.id())));
                availableCodes.put(api.id(), item.code());
            });
        }
        Map<String, List<String>> bindings = new LinkedHashMap<>();
        skillGrants.forEach((skill, ids) -> bindings.put(skill, ids.stream().filter(availableCodes::containsKey)
                .map(availableCodes::get).sorted().toList()));
        return new Catalog(skills, List.copyOf(entries), Map.copyOf(bindings), List.copyOf(unavailable));
    }

    private Map<ApiDescriptor, InterfaceMetadata> serviceMetadata(List<ApiDescriptor> apis) {
        ApiDescriptor first = apis.getFirst();
        try {
            Map<String, InterfaceMetadata> snapshot = catalogs.snapshot(first);
            Map<ApiDescriptor, InterfaceMetadata> verified = new LinkedHashMap<>();
            for (ApiDescriptor api : apis) {
                InterfaceMetadata item = metadataFor(api, snapshot);
                if (item != null) verified.put(api, item);
            }
            return verified;
        } catch (RuntimeException e) {
            log.warn("业务服务目录暂不可用 service={} type={}", first.service(), e.getClass().getSimpleName());
            return null;
        }
    }

    @PreDestroy
    void stopReaders() {
        readers.shutdownNow();
    }

    /** 只加载指定接口所属服务的元数据；授权和启停状态每次重新读取。 */
    public InterfaceMetadata findAccessible(UserContext user, String endpointCode) {
        ApiDescriptor api = registry.findByCode(endpointCode).orElse(null);
        if (api == null || !api.enabled()) return null;
        if (!accessibleIds(user).contains(api.id())) return null;
        return metadataFor(api, catalogs.snapshot(api));
    }

    private InterfaceMetadata metadataFor(ApiDescriptor api, Map<String, InterfaceMetadata> snapshot) {
        InterfaceMetadata item = snapshot.get(api.endpointCode());
        if (item == null || !api.service().equals(item.service()) || !api.endpointCode().equals(item.code())) return null;
        if (api.kind().isWrite() != item.write()) throw new IllegalStateException("接口读写类型不一致");
        return item;
    }

    private Set<Long> accessibleIds(UserContext user) {
        var ids = new LinkedHashSet<>(authorization.apiSet(user.userId()));
        for (String skill : authorization.viewableSkills(user.userId())) {
            ids.addAll(authorization.runtimeApis(skill));
        }
        return ids;
    }

    public record Entry(InterfaceMetadata metadata, boolean directCallable) {}
    public record UnavailableEndpoint(String endpointCode, String name) {}
    public record Catalog(Set<String> skills, List<Entry> endpoints, Map<String, List<String>> skillEndpoints,
                          List<UnavailableEndpoint> unavailableEndpoints) {}
}
