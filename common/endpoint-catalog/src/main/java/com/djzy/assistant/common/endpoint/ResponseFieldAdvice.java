package com.djzy.assistant.common.endpoint;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature;
import java.lang.reflect.Type;
import java.util.Map;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdviceAdapter;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/** 在查数前检查字段，在业务返回之后裁剪 JSON。选择只保存在当前请求中。 */
@Order(Ordered.HIGHEST_PRECEDENCE)
@RestControllerAdvice
public final class ResponseFieldAdvice extends RequestBodyAdviceAdapter implements ResponseBodyAdvice<Object> {
    private static final String SELECTION = ResponseFieldAdvice.class.getName() + ".selection";

    private final RegisteredRouteCatalog catalog;
    private final ObjectMapper mapper;

    public ResponseFieldAdvice(RegisteredRouteCatalog catalog, ObjectMapper mapper) {
        this.catalog = catalog;
        // 裁剪只改变 JSON 字段，保留 BigDecimal 原来写出的精度和小数位。
        this.mapper = mapper.copy().configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false);
    }

    @Override
    public boolean supports(MethodParameter parameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        return ApiEnvelope.class.equals(parameter.getParameterType())
                && catalog.responseFields(parameter.getMethod()) != null;
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage input, MethodParameter parameter,
                                Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        var envelope = (ApiEnvelope<?>) body;
        if (envelope.args() == null) return body;
        var choice = catalog.responseFields(parameter.getMethod()).select(envelope.args());
        if (choice != null) {
            RequestContextHolder.currentRequestAttributes().setAttribute(SELECTION, choice, RequestAttributes.SCOPE_REQUEST);
        }
        return body;
    }

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        return catalog.responseFields(returnType.getMethod()) != null;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType contentType,
                                  Class<? extends HttpMessageConverter<?>> converterType,
                                  ServerHttpRequest request, ServerHttpResponse response) {
        if (body == null || !(request instanceof ServletServerHttpRequest servlet)
                || !(servlet.getServletRequest().getAttribute(SELECTION) instanceof ResponseFields.Selection choice)) {
            return body;
        }
        if (response instanceof ServletServerHttpResponse servletResponse) {
            int status = servletResponse.getServletResponse().getStatus();
            if (status < 200 || status >= 300) return body;
        }
        if (!MappingJackson2HttpMessageConverter.class.isAssignableFrom(converterType)) {
            throw new IllegalStateException("响应选列要求使用 Jackson 输出 JSON");
        }
        JsonNode selected = choice.project(mapper.valueToTree(body));
        response.getHeaders().remove(HttpHeaders.CONTENT_LENGTH);
        return selected;
    }

    @ExceptionHandler(ResponseFields.InvalidSelection.class)
    public ResponseEntity<Map<String, String>> invalidSelection(ResponseFields.InvalidSelection failure) {
        return ResponseEntity.badRequest().body(Map.of("code", "INVALID_RESULT_FIELD",
                "field", failure.field(), "error", UnifiedErrors.INVALID_REQUEST, "message", failure.getMessage()));
    }
}
