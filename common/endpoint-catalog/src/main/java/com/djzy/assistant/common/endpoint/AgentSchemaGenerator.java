package com.djzy.assistant.common.endpoint;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonValue;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import jakarta.validation.Valid;
import java.lang.annotation.Annotation;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 根据实际 DTO 及校验注解生成契约；遇到不能正确表达的类型时明确失败。 */
public final class AgentSchemaGenerator {
    private AgentSchemaGenerator() {}

    public static Map<String, Object> generate(Class<?> type) {
        if (!type.isRecord()) throw new IllegalArgumentException("接口参数必须是 record: " + type.getName());
        return schema(type, new LinkedHashSet<>(), true);
    }

    /** 输出契约只支持能准确描述的类型；不支持的动态结果由调用方标记为未知。 */
    public static Map<String, Object> generateOutput(Type type) {
        return schema(type, new LinkedHashSet<>(), false);
    }

    private static Map<String, Object> schema(Type type, Set<Class<?>> ancestors, boolean input) {
        if (type instanceof ParameterizedType parameterized) {
            if (!(parameterized.getRawType() instanceof Class<?> raw)) throw unsupported(type);
            Type[] args = parameterized.getActualTypeArguments();
            if (java.util.Collection.class.isAssignableFrom(raw) && args.length == 1) {
                return Map.of("type", "array", "items", nullable(schema(args[0], ancestors, input)));
            }
            if (Map.class.isAssignableFrom(raw) && args.length == 2 && args[0] == String.class) {
                return Map.of("type", "object", "additionalProperties", nullable(schema(args[1], ancestors, input)));
            }
            throw unsupported(type);
        }
        if (!(type instanceof Class<?> cls)) throw unsupported(type);
        if (cls == String.class || cls == Character.class || cls == char.class) return Map.of("type", "string");
        if (cls == java.util.UUID.class) return Map.of("type", "string", "format", "uuid");
        if (!input && cls == com.fasterxml.jackson.databind.JsonNode.class)
            return Map.of("type", List.of("object", "array", "string", "number", "boolean", "null"));
        if (cls == boolean.class || cls == Boolean.class) return Map.of("type", "boolean");
        if (cls == byte.class || cls == short.class || cls == int.class || cls == long.class
                || cls == Byte.class || cls == Short.class || cls == Integer.class || cls == Long.class
                || cls == java.math.BigInteger.class) return Map.of("type", "integer");
        if (cls == Float.class || cls == Double.class || cls == java.math.BigDecimal.class
                || cls == float.class || cls == double.class) return Map.of("type", "number");
        if (cls.isEnum()) {
            // Jackson 注解可改变枚举的输入值；不能把 Java 常量名误报为真实契约。
            if (cls.isAnnotationPresent(JsonFormat.class)) throw unsupported(type);
            for (var method : cls.getDeclaredMethods()) {
                if (method.isAnnotationPresent(JsonValue.class) || method.isAnnotationPresent(JsonCreator.class)) {
                    throw unsupported(type);
                }
            }
            for (var field : cls.getDeclaredFields()) {
                if (field.isEnumConstant() && (field.isAnnotationPresent(JsonProperty.class)
                        || field.isAnnotationPresent(JsonValue.class))) throw unsupported(type);
            }
            List<String> values = new ArrayList<>();
            for (Object value : cls.getEnumConstants()) values.add(((Enum<?>) value).name());
            return Map.of("type", "string", "enum", List.copyOf(values));
        }
        if (cls.isArray()) {
            // Jackson 对 byte[] 和 char[] 使用特殊的字符串表示。
            if (cls == byte[].class || cls == char[].class) throw unsupported(type);
            var items = schema(cls.getComponentType(), ancestors, input);
            return Map.of("type", "array", "items", cls.getComponentType().isPrimitive() ? items : nullable(items));
        }
        if (!input && (cls.isAnnotationPresent(com.fasterxml.jackson.databind.annotation.JsonSerialize.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.databind.annotation.JsonNaming.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonInclude.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonIgnoreProperties.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonTypeInfo.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonAutoDetect.class)
                || cls.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonFilter.class))) throw unsupported(type);
        if (!cls.isRecord() || !ancestors.add(cls)) throw unsupported(type);
        try {
            if (!input) {
                for (var method : cls.getDeclaredMethods()) {
                    if (method.isAnnotationPresent(JsonValue.class)
                            || method.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonAnyGetter.class)
                            || method.isAnnotationPresent(com.fasterxml.jackson.annotation.JsonGetter.class)) throw unsupported(type);
                }
            }
            Map<String, Object> properties = new LinkedHashMap<>();
            List<String> required = new ArrayList<>();
            for (RecordComponent component : cls.getRecordComponents()) {
                if (input) {
                    rejectUnsupportedConstraints(component.getAnnotations(), component.getName());
                    rejectUnsupportedConstraints(component.getAccessor().getAnnotations(), component.getName());
                } else {
                    if (annotation(component, com.fasterxml.jackson.annotation.JsonUnwrapped.class) != null
                            || annotation(component, com.fasterxml.jackson.databind.annotation.JsonSerialize.class) != null
                            || annotation(component, com.fasterxml.jackson.annotation.JsonFormat.class) != null) throw unsupported(type);
                    var include = annotation(component, com.fasterxml.jackson.annotation.JsonInclude.class);
                    if (include != null && include.value() != com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
                        throw unsupported(type);
                }
                JsonIgnore ignored = annotation(component, JsonIgnore.class);
                if (ignored != null && ignored.value()) continue;
                JsonProperty json = annotation(component, JsonProperty.class);
                if (json != null && json.access() != JsonProperty.Access.AUTO) {
                    throw new IllegalArgumentException("暂不支持自定义输入输出方向的字段: " + component.getName());
                }
                String name = jsonName(component);
                if (input) rejectUnsupportedTypeUse(component.getAnnotatedType(), false);
                if (input && containsNestedRecord(component.getGenericType()) && annotation(component, Valid.class) == null) {
                    throw new IllegalArgumentException("嵌套对象必须启用 @Valid 级联校验: " + name);
                }
                Map<String, Object> field = new LinkedHashMap<>(schema(component.getGenericType(), ancestors, input));
                AgentField info = annotation(component, AgentField.class);
                if (info != null) {
                    field.put("description", info.description());
                    if (!info.example().isBlank()) field.put("example", info.example());
                    if (!info.source().isBlank()) field.put("x-source", info.source());
                    if (info.options()) field.put("x-field-options", true);
                    if (!input && info.analysisContext()) field.put("x-analysis-context", true);
                    if (info.analysisPage()) field.put("x-analysis-page", true);
                    if (!input && info.selectable()) field.put("x-selectable", true);
                }
                if (!input) {
                    if (!component.getType().isPrimitive()) field = new LinkedHashMap<>(nullable(field));
                    if (properties.putIfAbsent(name, Map.copyOf(field)) != null) {
                        throw new IllegalArgumentException("重复 JSON 字段: " + name);
                    }
                    continue;
                }
                Pattern pattern = annotation(component, Pattern.class);
                if (pattern != null) {
                    if (!"string".equals(field.get("type"))) {
                        throw new IllegalArgumentException("@Pattern 仅支持字符串: " + name);
                    }
                    if (pattern.flags().length != 0) throw new IllegalArgumentException("暂不支持带 flags 的正则约束: " + name);
                    // Bean Validation 校验整个字符串，JSON Schema 的 pattern 默认查找子串。
                    field.put("pattern", "^(?:" + pattern.regexp() + ")$(?![\\s\\S])");
                }
                Size size = annotation(component, Size.class);
                if (size != null) {
                    String kind = (String) field.get("type");
                    if (!"array".equals(kind) && !"string".equals(kind)
                            && !(Map.class.isAssignableFrom(component.getType()))) {
                        throw new IllegalArgumentException("不支持该字段的 @Size 约束: " + name);
                    }
                    String min = "array".equals(kind) ? "minItems" : "string".equals(kind) ? "minLength" : "minProperties";
                    String max = "array".equals(kind) ? "maxItems" : "string".equals(kind) ? "maxLength" : "maxProperties";
                    if (size.min() > 0) field.put(min, size.min());
                    if (size.max() < Integer.MAX_VALUE) field.put(max, size.max());
                }
                Min min = annotation(component, Min.class);
                Max max = annotation(component, Max.class);
                if ((min != null || max != null) && !"integer".equals(field.get("type"))
                        && !"number".equals(field.get("type"))) {
                    throw new IllegalArgumentException("暂不支持非数值字段的最值约束: " + name);
                }
                if (min != null) field.put("minimum", min.value());
                if (max != null) field.put("maximum", max.value());
                boolean notBlank = annotation(component, NotBlank.class) != null;
                boolean notEmpty = annotation(component, NotEmpty.class) != null;
                boolean nonNull = component.getType().isPrimitive() || annotation(component, NotNull.class) != null
                        || notBlank || notEmpty;
                if (notBlank && !"string".equals(field.get("type"))) {
                    throw new IllegalArgumentException("@NotBlank 仅支持字符串: " + name);
                }
                if (notBlank) {
                    if (pattern == null) field.put("pattern", "\\S");
                    else field.put("allOf", List.of(Map.of("pattern", "\\S")));
                }
                if (notEmpty || notBlank) {
                    String kind = (String) field.get("type");
                    String key = "string".equals(kind) ? "minLength" : "array".equals(kind) ? "minItems"
                            : Map.class.isAssignableFrom(component.getType()) ? "minProperties" : null;
                    if (key == null) throw new IllegalArgumentException("不支持该字段的非空约束: " + name);
                    field.put(key, Math.max(1, ((Number) field.getOrDefault(key, 0)).intValue()));
                }
                if (annotation(component, NotNull.class) != null || notBlank || notEmpty
                        || (json != null && json.required())) required.add(name);
                if (!nonNull) {
                    field = new LinkedHashMap<>(nullable(field));
                }
                if (properties.putIfAbsent(name, Map.copyOf(field)) != null) {
                    throw new IllegalArgumentException("重复 JSON 字段: " + name);
                }
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("type", "object");
            result.put("properties", Map.copyOf(properties));
            if (!required.isEmpty()) result.put("required", List.copyOf(required));
            result.put("additionalProperties", !input);
            AgentFieldChoice choice = input ? cls.getAnnotation(AgentFieldChoice.class) : null;
            if (choice != null) {
                List<String> names = List.of(choice.fields());
                if (names.size() < 2 || Set.copyOf(names).size() != names.size() || !properties.keySet().containsAll(names)) {
                    throw new IllegalArgumentException("互斥字段必须引用不同的请求属性: " + cls.getSimpleName());
                }
                List<Object> alternatives = new ArrayList<>();
                for (String name : names) {
                    // JSON null 等价于未设置。一个有效分支代表该参数有值。
                    alternatives.add(Map.of("required", List.of(name), "properties", Map.of(name, Map.of("not", Map.of("type", "null")))));
                }
                if (!choice.required()) alternatives.add(Map.of("not", Map.of("anyOf", List.copyOf(alternatives))));
                result.put("oneOf", List.copyOf(alternatives));
            }
            return Map.copyOf(result);
        } finally {
            ancestors.remove(cls);
        }
    }

    private static boolean containsNestedRecord(Type type) {
        if (type instanceof Class<?> cls) {
            return cls.isRecord() || (cls.isArray() && containsNestedRecord(cls.getComponentType()));
        }
        if (type instanceof ParameterizedType parameterized) {
            for (Type argument : parameterized.getActualTypeArguments()) {
                if (containsNestedRecord(argument)) return true;
            }
        }
        return false;
    }

    private static void rejectUnsupportedConstraints(Annotation[] annotations, String field) {
        Set<Class<? extends Annotation>> supported = Set.of(NotNull.class, NotBlank.class, NotEmpty.class,
                Pattern.class, Size.class, Min.class, Max.class);
        for (Annotation annotation : annotations) {
            Class<? extends Annotation> type = annotation.annotationType();
            if (type.isAnnotationPresent(jakarta.validation.Constraint.class) && !supported.contains(type)) {
                throw new IllegalArgumentException("暂不支持字段校验约束: " + field + " / " + type.getName());
            }
        }
    }

    private static void rejectUnsupportedTypeUse(java.lang.reflect.AnnotatedType type, boolean nested) {
        if (nested) {
            for (Annotation annotation : type.getAnnotations()) {
                if (annotation.annotationType().getName().startsWith("jakarta.validation.")) {
                    throw new IllegalArgumentException("暂不支持容器元素上的校验约束: " + type.getType().getTypeName());
                }
            }
        }
        if (type instanceof java.lang.reflect.AnnotatedParameterizedType parameterized) {
            for (var argument : parameterized.getAnnotatedActualTypeArguments()) rejectUnsupportedTypeUse(argument, true);
        } else if (type instanceof java.lang.reflect.AnnotatedArrayType array) {
            rejectUnsupportedTypeUse(array.getAnnotatedGenericComponentType(), true);
        }
    }

    private static Map<String, Object> nullable(Map<String, Object> schema) {
        Map<String, Object> result = new LinkedHashMap<>(schema);
        if (schema.get("type") instanceof List<?> types) {
            var nullableTypes = new LinkedHashSet<Object>(types);
            nullableTypes.add("null");
            result.put("type", List.copyOf(nullableTypes));
        } else result.put("type", List.of(schema.get("type"), "null"));
        if (schema.get("enum") instanceof List<?> values) {
            List<Object> alternatives = new ArrayList<>(values);
            alternatives.add(null);
            result.put("enum", java.util.Collections.unmodifiableList(alternatives));
        }
        return Map.copyOf(result);
    }

    static String jsonName(RecordComponent component) {
        JsonProperty property = annotation(component, JsonProperty.class);
        return property == null || property.value().isBlank() ? component.getName() : property.value();
    }

    private static <T extends Annotation> T annotation(RecordComponent component, Class<T> type) {
        T result = component.getAnnotation(type);
        if (result == null) result = component.getAccessor().getAnnotation(type);
        return result;
    }

    private static IllegalArgumentException unsupported(Type type) {
        return new IllegalArgumentException("尚不能安全生成该参数类型的契约: " + type.getTypeName());
    }
}
