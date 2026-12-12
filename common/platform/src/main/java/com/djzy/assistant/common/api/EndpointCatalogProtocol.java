package com.djzy.assistant.common.api;

import java.util.List;
import java.util.Map;

/** 接口服务向可信网关提供代码元数据的内部协议。 */
public final class EndpointCatalogProtocol {
    public static final String PREFIX = "/_assistant-internal/";
    public static final String SUMMARIES_PATH = PREFIX + "endpoint-summaries";
    public static final String DETAILS_PATH = PREFIX + "endpoint-details";
    public static final String OPTIONS_PATH = PREFIX + "field-options";

    /** 摘要和详情都从参数契约提取可查询选项的 JSON 字段名。 */
    public static List<String> optionFields(Map<String, Object> schema) {
        if (schema == null || !(schema.get("properties") instanceof Map<?, ?> fields)) return List.of();
        return fields.entrySet().stream()
                .filter(entry -> entry.getValue() instanceof Map<?, ?> field
                        && Boolean.TRUE.equals(field.get("x-field-options")))
                .map(entry -> String.valueOf(entry.getKey())).sorted().toList();
    }

    public record FieldOptions(String field, String query, String cursor) {
        public boolean valid() {
            return field != null && field.matches("[A-Za-z0-9_]{1,64}")
                    && (query == null || query.length() <= 128)
                    && (cursor == null || cursor.matches("[a-z][a-z0-9_]{1,63}"));
        }
    }

    public record FieldOptionsRequest(String endpointCode, String userId, FieldOptions options) {}
    private static final java.util.Set<String> METHODS = java.util.Set.of("GET", "POST", "PUT", "PATCH", "DELETE");

    public static boolean supportsMethod(String method) {
        return method != null && METHODS.contains(method);
    }

    private EndpointCatalogProtocol() {}
}
