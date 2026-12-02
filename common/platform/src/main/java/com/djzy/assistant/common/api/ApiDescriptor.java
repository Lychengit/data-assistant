package com.djzy.assistant.common.api;

import java.util.Objects;

/** 数据库接口授权主体；执行路由在网关调用时由代码元数据提供。 */
public record ApiDescriptor(long id, String name, String service, String httpMethod, String httpPath,
        ApiKind kind, boolean enabled, String endpointCode) {
    public ApiDescriptor {
        Objects.requireNonNull(service, "service");
        Objects.requireNonNull(kind, "kind");
        ApiRoute route = new ApiRoute(service, httpMethod, httpPath);
        service = route.service();
        httpMethod = route.httpMethod();
        httpPath = route.httpPath();
        name = name == null || name.isBlank() ? route.toolName() : name;
        if (endpointCode != null && !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("接口业务编码无效");
        }
    }

    public ApiRoute route() { return new ApiRoute(service, httpMethod, httpPath); }

    public ApiDescriptor withEnabled(boolean value) {
        return new ApiDescriptor(id, name, service, httpMethod, httpPath, kind, value, endpointCode);
    }
}
