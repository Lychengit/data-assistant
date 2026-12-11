package com.djzy.assistant.common.api;

/** 聊天计划管理接口的保留编码及其唯一授权技能，与部署种子保持一致。 */
public final class ScheduledTaskCapability {
    public static final String SKILL_CODE = "skill_0cca0fb2fdb8e9ed4c51af6d4544984e";
    public static final String SERVICE = "agent-service";

    private ScheduledTaskCapability() {}

    public static boolean isManagementEndpoint(String code) {
        return code != null && code.startsWith("scheduled-task.");
    }
}
