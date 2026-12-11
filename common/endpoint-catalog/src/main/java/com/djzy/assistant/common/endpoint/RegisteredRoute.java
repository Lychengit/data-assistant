package com.djzy.assistant.common.endpoint;

import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import java.util.Objects;

/**
 * 启动时由 Spring 实际路由和接口注解生成的内存快照，供写确认和审计使用。
 *
 * @param httpMethod HTTP 方法（大写）
 * @param httpPath 接口路径
 * @param kind 副作用等级，决定重试、超时和默认确认行为
 * @param confirmation 接口声明的人工确认策略
 */
public record RegisteredRoute(String httpMethod, String httpPath, ApiKind kind, ConfirmationPolicy confirmation) {

    public RegisteredRoute {
        Objects.requireNonNull(httpMethod, "httpMethod");
        Objects.requireNonNull(httpPath, "httpPath");
        kind = kind == null ? ApiKind.READ : kind;
        Objects.requireNonNull(confirmation, "confirmation");
    }

    public RegisteredRoute(String httpMethod, String httpPath, ApiKind kind) {
        this(httpMethod, httpPath, kind, ConfirmationPolicy.DEFAULT);
    }

    /** 集合比对用的键：{@code POST /doctor/performance}。 */
    public String key() {
        return httpMethod + " " + httpPath;
    }

    public static String keyOf(String httpMethod, String httpPath) {
        return httpMethod + " " + httpPath;
    }
}
