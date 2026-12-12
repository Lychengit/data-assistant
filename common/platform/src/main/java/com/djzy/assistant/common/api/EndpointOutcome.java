package com.djzy.assistant.common.api;

/** 网关对这次调用的执行判断。该头由网关生成，业务响应不能传入此头。 */
public enum EndpointOutcome {
    COMPLETED, NOT_SENT, REJECTED, UNKNOWN;

    public static final String HEADER = "X-Assistant-Execution";

    public static EndpointOutcome parse(String value) {
        if (value == null) return null;
        try { return valueOf(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }
}
