package com.djzy.assistant.spi.tool;

import java.util.Optional;
import java.util.Set;

/** 统一调用工具的程序内部接口副作用信息，不由模型提供。 */
public final class EndpointToolPolicy {
    public static final String TOOL_NAME = "call_interface";
    private static final String READ = "endpoint-read:";
    private static final String WRITE = "endpoint-write:";
    private EndpointToolPolicy() {}

    public static String tag(String endpointCode, boolean write) {
        if (endpointCode == null || !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("接口编码无效");
        }
        return (write ? WRITE : READ) + endpointCode;
    }

    /** 未列出或互相矛盾的编码没有执行权限。 */
    public static Optional<Boolean> isWrite(Set<String> tags, Object endpointCode) {
        if (!(endpointCode instanceof String code) || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) return Optional.empty();
        boolean read = tags.contains(READ + code);
        boolean write = tags.contains(WRITE + code);
        return read == write ? Optional.empty() : Optional.of(write);
    }
}
