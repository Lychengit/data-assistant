package com.djzy.assistant.common.api;

import java.util.Set;

/** 聊天计划管理接口的保留编码及其唯一授权技能，与部署种子保持一致。 */
public final class ScheduledTaskCapability {
    public static final String SKILL_CODE = "skill_0cca0fb2fdb8e9ed4c51af6d4544984e";
    public static final String SERVICE = "agent-service";
    public static final String OPERATION_ID_PATTERN = "sop-[a-f0-9]{8}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{4}-[a-f0-9]{12}";
    private static final Set<String> WRITE_OPERATIONS = Set.of("scheduled-task.create", "scheduled-task.update",
            "scheduled-task.delete", "scheduled-task.resolve");

    private ScheduledTaskCapability() {}

    public static boolean isManagementEndpoint(String code) {
        return code != null && code.startsWith("scheduled-task.");
    }

    public static boolean writesPlan(String code) {
        return code != null && WRITE_OPERATIONS.contains(code);
    }

    public static boolean isOperationId(String value) {
        return value != null && value.matches(OPERATION_ID_PATTERN);
    }
}
