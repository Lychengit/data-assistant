package com.djzy.assistant.spi.tool;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;

/** 统一调用工具使用的受信接口副作用、确认及沙箱上传策略。 */
public final class EndpointToolPolicy {
    public static final String TOOL_NAME = "call_interface";
    public static final String WRITE_CONTEXT = "platform.endpoint.write";
    private static final String READ = "endpoint-read:";
    private static final String WRITE = "endpoint-write:";
    private static final String NO_CONFIRMATION = "endpoint-no-confirmation:";
    private static final String SANDBOX_UPLOAD = "endpoint-sandbox-upload:";
    private EndpointToolPolicy() {}

    public static String tag(String endpointCode, boolean write) {
        if (endpointCode == null || !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("接口编码无效");
        }
        return (write ? WRITE : READ) + endpointCode;
    }

    public static Set<String> tags(
            String endpointCode, boolean write, boolean confirmationRequired, boolean sandboxUpload) {
        String sideEffect = tag(endpointCode, write);
        if (!write) return Set.of(sideEffect);
        Set<String> tags = new HashSet<>();
        tags.add(sideEffect);
        if (!confirmationRequired) tags.add(NO_CONFIRMATION + endpointCode);
        if (sandboxUpload) tags.add(SANDBOX_UPLOAD + endpointCode);
        return Set.copyOf(tags);
    }

    /** 未列出或互相矛盾的编码没有执行权限。 */
    public static Optional<Boolean> isWrite(Set<String> tags, Object endpointCode) {
        if (!(endpointCode instanceof String code) || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) return Optional.empty();
        boolean read = tags.contains(READ + code);
        boolean write = tags.contains(WRITE + code);
        return read == write ? Optional.empty() : Optional.of(write);
    }

    /** 只有目录中明确标注的写接口可从沙箱读取上传内容。 */
    public static boolean allowsSandboxUpload(Set<String> tags, Object endpointCode) {
        return isWrite(tags, endpointCode).orElse(false) && tags.contains(SANDBOX_UPLOAD + endpointCode);
    }

    /** 写接口默认需要确认，目录明确免确认时才跳过。 */
    public static Optional<Boolean> requiresConfirmation(Set<String> tags, Object endpointCode) {
        return isWrite(tags, endpointCode).map(write -> write && !tags.contains(NO_CONFIRMATION + endpointCode));
    }
}
