package com.djzy.assistant.spi.tool;

import java.util.Optional;
import java.util.Set;

/** 统一调用工具使用的受信接口副作用及确认策略。 */
public final class EndpointToolPolicy {
    public static final String TOOL_NAME = "call_interface";
    public static final String WRITE_CONTEXT = "platform.endpoint.write";
    private static final String READ = "endpoint-read:";
    private static final String WRITE = "endpoint-write:";
    private static final String NO_CONFIRMATION = "endpoint-no-confirmation:";
    private EndpointToolPolicy() {}

    public static String tag(String endpointCode, boolean write) {
        if (endpointCode == null || !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("接口编码无效");
        }
        return (write ? WRITE : READ) + endpointCode;
    }

    public static Set<String> tags(String endpointCode, boolean write, boolean confirmationRequired) {
        String sideEffect = tag(endpointCode, write);
        return write && !confirmationRequired ? Set.of(sideEffect, NO_CONFIRMATION + endpointCode) : Set.of(sideEffect);
    }

    /** 未列出或互相矛盾的编码没有执行权限。 */
    public static Optional<Boolean> isWrite(Set<String> tags, Object endpointCode) {
        if (!(endpointCode instanceof String code) || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) return Optional.empty();
        boolean read = tags.contains(READ + code);
        boolean write = tags.contains(WRITE + code);
        return read == write ? Optional.empty() : Optional.of(write);
    }

    /** 旧目录只有读写标记，写接口沿用原有确认规则。 */
    public static Optional<Boolean> requiresConfirmation(Set<String> tags, Object endpointCode) {
        return isWrite(tags, endpointCode).map(write -> write && !tags.contains(NO_CONFIRMATION + endpointCode));
    }
}
