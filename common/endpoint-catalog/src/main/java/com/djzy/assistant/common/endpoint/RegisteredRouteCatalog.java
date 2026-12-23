package com.djzy.assistant.common.endpoint;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.security.Hmac;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonView;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.annotation.Annotation;
import java.lang.reflect.Method;
import java.lang.reflect.Parameter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import javax.sql.DataSource;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.MethodParameter;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * 扫描 Spring 的实际路由及接口注解，生成内存元数据，并为新编码建立不含授权的注册行。
 * 保留已有授权和启停状态；跨服务编码冲突或副作用等级变更时拒绝启动。
 */
public class RegisteredRouteCatalog implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(RegisteredRouteCatalog.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 框架自带的端点，不属于"业务接口"，不参与对账。 */
    private static final List<String> FRAMEWORK_PREFIXES = List.of("/error", "/actuator");

    private final RequestMappingHandlerMapping handlerMapping;
    private final SqlMapper sqlMapper;
    private final List<String> apiPrefixes;
    private final String serviceName;
    private final List<String> otherApiPrefixes;

    private volatile Map<String, RegisteredRoute> routes = Map.of();
    private volatile Map<String, EndpointMetadata> metadataByCode = Map.of();
    private volatile Map<String, ResponseFields> responseFieldsByCode = Map.of();

    public RegisteredRouteCatalog(
            RequestMappingHandlerMapping handlerMapping,
            DataSource dataSource,
            String apiPrefix,
            String serviceName) {
        this(handlerMapping, dataSource, apiPrefix, serviceName, List.of());
    }

    /** A mixed-purpose service may also serve user-facing controllers with their own authentication. */
    public RegisteredRouteCatalog(RequestMappingHandlerMapping handlerMapping, DataSource dataSource,
            String apiPrefix, String serviceName, List<String> otherApiPrefixes) {
        this(handlerMapping, dataSource, List.of(apiPrefix), serviceName, otherApiPrefixes);
    }

    /** 一个服务可以同时提供多组内置接口，验签过滤器和路由检查共用同一前缀清单。 */
    public RegisteredRouteCatalog(RequestMappingHandlerMapping handlerMapping, DataSource dataSource,
            List<String> apiPrefixes, String serviceName, List<String> otherApiPrefixes) {
        this.handlerMapping = handlerMapping;
        this.sqlMapper = new SqlMapper(dataSource, RegisteredRouteCatalog.class);
        this.apiPrefixes = List.copyOf(apiPrefixes);
        this.serviceName = serviceName;
        this.otherApiPrefixes = List.copyOf(otherApiPrefixes);
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        // 从 Spring 已装配的真实路由读注解，再生成接口编码、参数结构和确认规则。
        Map<String, Method> actual = scanHandlers();
        Map<String, RegisteredRoute> byPath = new LinkedHashMap<>();
        Map<String, EndpointMetadata> byCode = new LinkedHashMap<>();
        Map<String, ResponseFields> fieldSelections = new LinkedHashMap<>();
        actual.forEach((key, method) -> {
            AgentEndpoint annotation = method.getAnnotation(AgentEndpoint.class);
            if (annotation == null || !annotation.code().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
                throw new IllegalStateException("业务接口必须声明合法 @AgentEndpoint code: " + key);
            }
            if (annotation.name().isBlank() || annotation.name().length() > 128 || annotation.summary().isBlank()) {
                throw new IllegalStateException("业务接口必须声明有效的名称和用途: " + key);
            }
            int separator = key.indexOf(' ');
            RegisteredRoute route = new RegisteredRoute(key.substring(0, separator), key.substring(separator + 1),
                    annotation.sideEffect(), annotation.confirmation());
            if (annotation.analysisSource() && (route.kind().isWrite() || route.confirmation().requiresConfirmation(false))) {
                throw new IllegalStateException("分析数据源必须为无需确认的只读接口: " + annotation.code());
            }
            if (byPath.putIfAbsent(route.httpPath(), route) != null) {
                throw new IllegalStateException("业务接口路径重复，无法可靠审计和确认: " + route.httpPath());
            }
            Class<?> argsType = argsTypeOf(method);
            var output = outputSchemaOf(method);
            if (output == null) {
                throw new IllegalStateException("无法推断接口 " + annotation.code() + " 的响应契约，请在方法签名使用明确的返回类型");
            }
            Map<String, Object> input;
            try {
                input = AgentSchemaGenerator.generate(argsType);
                var select = ResponseFields.describe(argsType, output);
                if (select.isPresent()) {
                    if (AnnotatedElementUtils.hasAnnotation(method, JsonView.class)) {
                        throw new IllegalArgumentException("@JsonView 和自动选列不能用于同一个接口");
                    }
                    var fields = select.get();
                    input = fields.addTo(input);
                    fieldSelections.put(annotation.code(), fields);
                }
            } catch (IllegalArgumentException failure) {
                throw new IllegalStateException("接口 " + annotation.code() + " 的字段契约无效：" + failure.getMessage(), failure);
            }
            EndpointMetadata draft = new EndpointMetadata(annotation.code(), annotation.name(),
                    annotation.summary(), List.of(annotation.whenToUse()), List.of(annotation.whenNotToUse()),
                    serviceName, route.httpMethod(), route.httpPath(), route.kind().isWrite(),
                    input, output, annotation.analysisSource(), route.confirmation(), null);
            EndpointMetadata metadata = draft.withVersion(metadataVersion(draft));
            if (byCode.putIfAbsent(annotation.code(), metadata) != null) {
                throw new IllegalStateException("接口 code 重复: " + annotation.code());
            }
        });
        verifyProtected(byPath.values());
        // 新编码只建立授权主体，不授予角色或技能；已存在编码绝不被旧实例覆盖。
        byCode.values().forEach(this::registerIdentity);
        this.metadataByCode = Map.copyOf(byCode);
        this.responseFieldsByCode = Map.copyOf(fieldSelections);
        this.routes = Map.copyOf(byPath);
        log.info("接口注册自检通过：service={} 接口数={} routes={}", serviceName, routes.size(), routes.keySet());
    }

    // 在授权库登记接口身份，随后核验同一编码仍指向同一服务及读写类型。
    private void registerIdentity(EndpointMetadata metadata) {
        sqlMapper.write("registerEndpoint", params(
                        "code", metadata.code(),
                        "name", metadata.name(),
                        "service", metadata.service(),
                        "httpMethod", metadata.httpMethod(),
                        "httpPath", metadata.httpPath(),
                        "kind", metadata.write() ? "write" : "read"));
        List<Map<String, Object>> rows = sqlMapper.<Map<String, Object>>list("findRegistration", params("code", metadata.code()));
        if (rows.size() != 1 || !metadata.service().equals(String.valueOf(rows.get(0).get("service")))
                || !((metadata.write() ? "write" : "read").equalsIgnoreCase(String.valueOf(rows.get(0).get("kind"))))) {
            throw new IllegalStateException("接口编码冲突、未迁移或副作用类型不一致: " + metadata.code());
        }
    }

    /** 按 code 查找启动时由接口和 DTO 注解生成的不可变元数据。 */
    public Optional<EndpointMetadata> metadata(String code) {
        return Optional.ofNullable(metadataByCode.get(code));
    }

    /** 返回服务启动时生成的只读快照，供可信网关获取。 */
    public List<EndpointMetadata> metadataSnapshot() {
        return metadataByCode.values().stream()
                .sorted(java.util.Comparator.comparing(EndpointMetadata::code)).toList();
    }

    public record EndpointMetadata(String code, String name, String summary,
            List<String> whenToUse, List<String> whenNotToUse, String service, String httpMethod,
            String httpPath, boolean write, Map<String, Object> paramSchema,
            Map<String, Object> resultSchema, @JsonInclude(JsonInclude.Include.NON_DEFAULT) boolean analysisSource,
            @JsonInclude(JsonInclude.Include.NON_NULL) ConfirmationPolicy confirmation, String metadataVersion) {
        public EndpointMetadata {
            // 默认策略沿用旧协议的字段集合，使既有端点在滚动发布时保持相同的目录版本。
            if (confirmation == ConfirmationPolicy.DEFAULT) confirmation = null;
        }

        EndpointMetadata withVersion(String version) {
            return new EndpointMetadata(code, name, summary, whenToUse, whenNotToUse, service, httpMethod,
                    httpPath, write, paramSchema, resultSchema, analysisSource, confirmation, version);
        }
    }

    /** 无法从声明类型可靠推断时返回 null，不猜测动态字段。 */
    static Map<String, Object> outputSchemaOf(Method method) {
        ResolvableType result = ResolvableType.forMethodReturnType(method);
        if (org.springframework.http.ResponseEntity.class.isAssignableFrom(method.getReturnType())) {
            result = result.getGeneric(0);
        }
        try {
            return AgentSchemaGenerator.generateOutput(result.getType());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    ResponseFields responseFields(Method method) {
        AgentEndpoint endpoint = method == null ? null : method.getAnnotation(AgentEndpoint.class);
        return endpoint == null ? null : responseFieldsByCode.get(endpoint.code());
    }

    private static String metadataVersion(EndpointMetadata metadata) {
        try {
            ObjectMapper canonical = MAPPER.copy()
                    .configure(com.fasterxml.jackson.databind.SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                    .configure(com.fasterxml.jackson.databind.MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true);
            return Hmac.sha256Hex(canonical.writeValueAsBytes(metadata));
        } catch (Exception e) {
            throw new IllegalStateException("无法计算接口元数据版本", e);
        }
    }

    /** 请求路径 → 注册快照。找不到说明启动自检被绕过了，正常永远找得到。 */
    public Optional<RegisteredRoute> find(String httpPath) {
        return Optional.ofNullable(routes.get(httpPath));
    }

    public RegisteredRoute require(String httpPath) {
        RegisteredRoute route = routes.get(httpPath);
        if (route == null) {
            throw new IllegalStateException("路径未注册（启动自检应当拦住这种配置）：" + httpPath);
        }
        return route;
    }

    // ---------- 代码里实际的接口 ----------

    private Map<String, Method> scanHandlers() {
        Map<String, Method> handlers = new LinkedHashMap<>();
        for (Map.Entry<RequestMappingInfo, org.springframework.web.method.HandlerMethod> entry :
                handlerMapping.getHandlerMethods().entrySet()) {
            if (InternalCatalogController.class.isAssignableFrom(entry.getValue().getBeanType())) continue;
            Set<String> patterns = entry.getKey().getPathPatternsCondition() == null
                    ? Set.of()
                    : entry.getKey().getPathPatternsCondition().getPatternValues();
            // 先把框架自带的端点摘掉再判 HTTP 方法：Spring Boot 的 BasicErrorController#error 用的是裸
            // @RequestMapping（没有方法限定），先调 verbOf 会让服务在启动时直接崩——而不是"少对账一条"。
            Set<String> business = new java.util.LinkedHashSet<>(patterns);
            business.removeIf(path -> isFrameworkPath(path)
                    || com.djzy.assistant.common.api.EndpointCatalogProtocol.OPTIONS_PATH.equals(path));
            if (!entry.getValue().hasMethodAnnotation(AgentEndpoint.class)) {
                business.removeIf(path -> otherApiPrefixes.stream()
                        .anyMatch(prefix -> path.equals(prefix) || path.startsWith(prefix + "/")));
            }
            if (business.isEmpty()) {
                continue;
            }
            String verb = verbOf(entry.getValue().getMethod());
            for (String pattern : business) {
                String key = RegisteredRoute.keyOf(verb, pattern);
                Method previous = handlers.put(key, entry.getValue().getMethod());
                if (previous != null) {
                    throw new IllegalStateException("同一路径被实现了两次：" + key);
                }
            }
        }
        return handlers;
    }

    /**
     * 接口必须显式声明 HTTP 方法（{@code @GetMapping} / {@code @PostMapping} …）。
     *
     * <p>不接受裸 {@code @RequestMapping}：方法留空意味着"任何方法都行"，
     * 会使实际转发和签名校验的执行边界模糊。
     */
    private static String verbOf(Method method) {
        for (Map.Entry<Class<? extends Annotation>, String> entry : Map.of(
                        GetMapping.class, "GET",
                        PostMapping.class, "POST",
                        PutMapping.class, "PUT",
                        DeleteMapping.class, "DELETE",
                        PatchMapping.class, "PATCH")
                .entrySet()) {
            if (AnnotatedElementUtils.hasAnnotation(method, entry.getKey())) {
                return entry.getValue();
            }
        }
        throw new IllegalStateException(
                "接口必须显式声明 HTTP 方法（@GetMapping/@PostMapping…）：" + method.getDeclaringClass().getName()
                        + "#" + method.getName());
    }

    private static boolean isFrameworkPath(String pattern) {
        return FRAMEWORK_PREFIXES.stream().anyMatch(pattern::startsWith);
    }

    private void verifyProtected(java.util.Collection<RegisteredRoute> declared) {
        List<String> uncovered = new ArrayList<>();
        for (RegisteredRoute route : declared) {
            if (apiPrefixes.stream().noneMatch(prefix -> route.httpPath().startsWith(prefix + "/"))) {
                uncovered.add(route.key());
            }
        }
        if (!uncovered.isEmpty()) {
            throw new IllegalStateException("以下接口不在验签保护前缀 " + apiPrefixes
                    + " 内，等于把端点敞开给任何能连上本服务的人：" + uncovered);
        }
    }

    static Class<?> argsTypeOf(Method handler) {
        for (int i = 0; i < handler.getParameterCount(); i++) {
            Parameter parameter = handler.getParameters()[i];
            if (!parameter.isAnnotationPresent(RequestBody.class)) {
                continue;
            }
            if (parameter.getType() != ApiEnvelope.class || !parameter.isAnnotationPresent(Valid.class)) {
                throw new IllegalStateException("业务接口必须使用 @Valid @RequestBody ApiEnvelope<XxxArgs>: "
                        + handler.getName());
            }
            ResolvableType envelope = ResolvableType.forMethodParameter(new MethodParameter(handler, i));
            Class<?> args = envelope.getGeneric(0).resolve();
            if (args == null) {
                throw new IllegalStateException("无法解析 " + handler.getName()
                        + " 的入参类型，请显式写成 ApiEnvelope<XxxArgs>（不要用裸类型）");
            }
            return args;
        }
        throw new IllegalStateException("注册接口必须用 @RequestBody ApiEnvelope<XxxArgs> 接收信封：" + handler.getName());
    }

}
