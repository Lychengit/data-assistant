package com.djzy.assistant.common.api;

/** 接口服务向可信网关提供代码元数据的内部协议。 */
public final class EndpointCatalogProtocol {
    public static final String PREFIX = "/_assistant-internal/";
    public static final String CATALOG_PATH = PREFIX + "endpoints";
    private static final java.util.Set<String> METHODS = java.util.Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    public static boolean supportsMethod(String method) {
        return method != null && METHODS.contains(method);
    }

    private EndpointCatalogProtocol() {}
}
