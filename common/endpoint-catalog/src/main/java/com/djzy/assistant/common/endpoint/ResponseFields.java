package com.djzy.assistant.common.endpoint;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

/** 同一份公开列定义供接口详情、请求校验和 JSON 输出使用。 */
final class ResponseFields {
    private final Method accessor;
    private final String argument;
    private final String relativeTo;
    private final List<String> always;
    private final Map<String, String> choices;

    private ResponseFields(Method accessor, String argument, String relativeTo, List<String> always,
                           Map<String, String> choices) {
        this.accessor = accessor;
        this.argument = argument;
        this.relativeTo = relativeTo;
        this.always = always;
        this.choices = choices;
    }

    static Optional<ResponseFields> describe(Class<?> args, Map<String, Object> outputSchema) {
        var annotated = Arrays.stream(args.getRecordComponents())
                .filter(component -> component.isAnnotationPresent(AgentResultFields.class)).toList();
        if (annotated.isEmpty()) return Optional.empty();
        if (annotated.size() != 1) {
            throw new IllegalArgumentException("每个请求只允许一个 @AgentResultFields");
        }

        RecordComponent component = annotated.getFirst();
        if (!(component.getGenericType() instanceof ParameterizedType type)
                || type.getRawType() != List.class || type.getActualTypeArguments()[0] != String.class) {
            throw new IllegalArgumentException("@AgentResultFields 字段必须是 List<String>");
        }
        Method accessor = component.getAccessor();
        if (!accessor.trySetAccessible()) {
            throw new IllegalArgumentException("无法读取选列字段 " + component.getName());
        }

        AgentResultFields declaration = component.getAnnotation(AgentResultFields.class);
        // 多个副本必须生成相同顺序的字段选项和同一个契约版本。
        var choices = new TreeMap<String, String>();
        collect(schemaAt(outputSchema, declaration.relativeTo()), "", choices);
        if (choices.isEmpty()) {
            throw new IllegalArgumentException("返回类型没有声明可选择的响应字段");
        }
        var always = List.of(declaration.always());
        for (String path : always) {
            if (path.isEmpty()) throw new IllegalArgumentException("必返字段路径不能为空");
            schemaAt(outputSchema, path);
        }
        return Optional.of(new ResponseFields(accessor, AgentSchemaGenerator.jsonName(component),
                declaration.relativeTo(), always, Collections.unmodifiableMap(choices)));
    }

    Map<String, Object> addTo(Map<String, Object> inputSchema) {
        var properties = new LinkedHashMap<>(asMap(inputSchema.get("properties")));
        var field = new LinkedHashMap<>(asMap(properties.get(argument)));
        if (field.isEmpty()) {
            throw new IllegalArgumentException("请求契约中找不到选列字段 " + argument);
        }
        field.put("items", Map.of("type", "string", "enum", List.copyOf(choices.keySet())));
        field.putIfAbsent("minItems", 1);
        int max = ((Number) field.getOrDefault("maxItems", choices.size())).intValue();
        field.put("maxItems", Math.min(choices.size(), max));
        field.put("x-selectable-fields", choices.entrySet().stream()
                .map(entry -> Map.of("path", entry.getKey(), "description", entry.getValue())).toList());
        if (!relativeTo.isEmpty()) field.put("x-response-path", relativeTo);
        if (!always.isEmpty()) field.put("x-always-return", always);
        properties.put(argument, Map.copyOf(field));
        var contract = new LinkedHashMap<>(inputSchema);
        contract.put("properties", Map.copyOf(properties));
        return Map.copyOf(contract);
    }

    Selection select(Object args) {
        List<?> fields;
        try {
            fields = (List<?>) accessor.invoke(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取响应选列失败", e);
        }
        if (fields == null) return null;
        if (fields.isEmpty() || fields.size() > choices.size()) {
            throw new InvalidSelection(argument, "请选择接口详情中列出的响应字段");
        }
        var selection = new Selection();
        for (Object item : fields) {
            if (!(item instanceof String path) || !choices.containsKey(path)) {
                String message = item instanceof String unknown && unknown.length() <= 120
                        ? "不可选的响应字段「" + unknown + "」" : "响应字段必须使用接口详情中声明的名称";
                throw new InvalidSelection(argument, message);
            }
            selection.add(append(relativeTo, path));
        }
        always.forEach(selection::add);
        return selection;
    }

    /** 路径穿过数组时对每一项应用同样的选择，字典型对象使用 * 选择每个值。 */
    private static void collect(Map<String, Object> schema, String prefix, Map<String, String> fields) {
        if (!prefix.isEmpty() && Boolean.TRUE.equals(schema.get("x-selectable"))) {
            fields.put(prefix, String.valueOf(schema.getOrDefault("description", "")));
        }
        var value = arrayItem(schema);
        asMap(value.get("properties")).forEach((name, property) -> {
            if (!name.isEmpty() && !name.contains(".") && !"*".equals(name)) {
                collect(asMap(property), append(prefix, name), fields);
            }
        });
        var mapValue = asMap(value.get("additionalProperties"));
        if (!mapValue.isEmpty()) collect(mapValue, append(prefix, "*"), fields);
    }

    private static Map<String, Object> schemaAt(Map<String, Object> schema, String path) {
        if (path.isEmpty()) return schema;
        var current = schema;
        for (String part : path.split("\\.", -1)) {
            var value = arrayItem(current);
            current = "*".equals(part) ? asMap(value.get("additionalProperties"))
                    : asMap(asMap(value.get("properties")).get(part));
            if (part.isEmpty() || current.isEmpty()) {
                throw new IllegalArgumentException("响应契约中不存在字段路径 " + path);
            }
        }
        return current;
    }

    private static Map<String, Object> arrayItem(Map<String, Object> schema) {
        var current = schema;
        while (current.get("items") instanceof Map<?, ?> items) current = asMap(items);
        return current;
    }

    private static String append(String prefix, String name) {
        return prefix.isEmpty() ? name : prefix + "." + name;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> asMap(Object value) {
        return value instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
    }

    static final class Selection {
        private final Map<String, Selection> children = new LinkedHashMap<>();
        private boolean whole;

        private void add(String path) {
            var current = this;
            for (String part : path.split("\\.")) {
                current = current.children.computeIfAbsent(part, ignored -> new Selection());
            }
            current.whole = true;
        }

        JsonNode project(JsonNode node) {
            if (whole || node.isNull()) return node;
            if (node.isArray()) {
                var output = JsonNodeFactory.instance.arrayNode(node.size());
                node.forEach(item -> output.add(project(item)));
                return output;
            }
            if (node.isObject()) {
                var output = JsonNodeFactory.instance.objectNode();
                node.fields().forEachRemaining(entry -> {
                    var child = children.getOrDefault(entry.getKey(), children.get("*"));
                    if (child != null) output.set(entry.getKey(), child.project(entry.getValue()));
                });
                return output;
            }
            throw new IllegalStateException("实际 JSON 响应与可选字段契约不符");
        }
    }

    static final class InvalidSelection extends IllegalArgumentException {
        private final String field;

        InvalidSelection(String field, String message) {
            super(message);
            this.field = field;
        }

        String field() {
            return field;
        }
    }
}
