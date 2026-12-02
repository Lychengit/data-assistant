package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRegistry;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.UserContext;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;

/** 每次按当前授权关联代码元数据；缓存只保留服务元数据，不保存授权结果。 */
@Component
public final class AuthorizedInterfaceCatalog {
    private final AuthorizationService authorization;
    private final ApiRegistry registry;
    private final InterfaceCatalogClient catalogs;

    public AuthorizedInterfaceCatalog(AuthorizationService authorization, ApiRegistry registry, InterfaceCatalogClient catalogs) {
        this.authorization = authorization;
        this.registry = registry;
        this.catalogs = catalogs;
    }

    public Map<String, InterfaceMetadata> accessible(UserContext user) {
        Map<String, InterfaceMetadata> result = new LinkedHashMap<>();
        for (ApiDescriptor api : registry.findByIds(accessibleIds(user))) {
            if (!api.enabled() || api.endpointCode() == null) continue;
            InterfaceMetadata item = catalogs.snapshot(api).get(api.endpointCode());
            if (item == null || !api.service().equals(item.service()) || !api.endpointCode().equals(item.code())) continue;
            if (api.kind().isWrite() != item.write()) throw new IllegalStateException("接口读写类型不一致");
            if (result.putIfAbsent(item.code(), item) != null) throw new IllegalStateException("接口编码重复");
        }
        return result;
    }

    /** 只加载指定接口所属服务的元数据；授权和启停状态每次重新读取。 */
    public InterfaceMetadata findAccessible(UserContext user, String endpointCode) {
        ApiDescriptor api = registry.findByCode(endpointCode).orElse(null);
        if (api == null || !api.enabled()) return null;
        if (!accessibleIds(user).contains(api.id())) return null;
        return metadataFor(api, endpointCode);
    }

    private InterfaceMetadata metadataFor(ApiDescriptor api, String endpointCode) {
        InterfaceMetadata item = catalogs.snapshot(api).get(endpointCode);
        if (item == null || !api.service().equals(item.service()) || !endpointCode.equals(item.code())) return null;
        if (api.kind().isWrite() != item.write()) throw new IllegalStateException("接口读写类型不一致");
        return item;
    }

    private java.util.Set<Long> accessibleIds(UserContext user) {
        var ids = new LinkedHashSet<>(authorization.apiSet(user.userId()));
        for (String skill : authorization.viewableSkills(user.userId())) {
            ids.addAll(authorization.runtimeApis(skill));
        }
        return ids;
    }

    /** 只返回当前可见且被技能声明的接口，执行时仍需重新检查技能和接口授权。 */
    public Map<String, List<String>> skillEndpoints(UserContext user, Map<String, InterfaceMetadata> accessible) {
        Map<String, List<String>> result = new LinkedHashMap<>();
        for (String skill : authorization.viewableSkills(user.userId())) {
            var codes = registry.findByIds(authorization.runtimeApis(skill)).stream()
                    .filter(ApiDescriptor::enabled)
                    .map(ApiDescriptor::endpointCode).filter(java.util.Objects::nonNull)
                    .collect(java.util.stream.Collectors.toSet());
            List<String> selected = accessible.values().stream()
                    .filter(item -> codes.contains(item.code()))
                    .map(InterfaceMetadata::code).sorted().toList();
            result.put(skill, selected);
        }
        return result;
    }
}
