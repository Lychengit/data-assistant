package com.djzy.assistant.iface.doctor.catalog;

import com.djzy.assistant.common.api.ApiKind;
import java.util.Objects;

/**
 * 启动时由 Spring 实际路由和接口注解生成的内存快照，供写确认和审计使用。
 *
 * @param httpMethod HTTP 方法（大写）
 * @param httpPath 接口路径
 * @param kind 副作用等级（§4.6）：只决定确认 / 超时 / 重试，**不是权限**
 */
public record RegisteredRoute(String httpMethod, String httpPath, ApiKind kind) {

    public RegisteredRoute {
        Objects.requireNonNull(httpMethod, "httpMethod");
        Objects.requireNonNull(httpPath, "httpPath");
        kind = kind == null ? ApiKind.READ : kind;
    }

    /** 集合比对用的键：{@code POST /doctor/performance}。 */
    public String key() {
        return httpMethod + " " + httpPath;
    }

    public static String keyOf(String httpMethod, String httpPath) {
        return httpMethod + " " + httpPath;
    }
}
