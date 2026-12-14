package com.djzy.assistant.common.api;

/** 系统功能与唯一管理技能的对应关系。角色仅保存功能编码，名称只用于显示。 */
public enum SystemFeature {
    SCHEDULED_TASK("定时任务", "安排和管理本人计划，按计划执行并推送结果",
            "聊天定时任务", ScheduledTaskCapability.SKILL_CODE, "scheduled-task.", "/scheduled-tasks"),
    USER_MEMORY("用户记忆", "使用本人偏好、工作摘要和授权的跨聊天记录",
            "用户记忆管理", "skill_7c710079d6d74a3489b21dc0c9dfd123", "user-memory.", "/user-memory"),
    PERSONAL_SKILL("个人技能", "从对话创建、管理和使用本人的个人技能",
            "个人技能管理", "skill_a38236b4507d4a7ea4d4eb4a245da621", "personal-skill.", "/personal-skills");

    public static final String SERVICE = "agent-service";
    private final String title;
    private final String description;
    private final String skillName;
    private final String skillCode;
    private final String endpointPrefix;
    private final String path;

    SystemFeature(String title, String description, String skillName, String skillCode, String endpointPrefix, String path) {
        this.title = title;
        this.description = description;
        this.skillName = skillName;
        this.skillCode = skillCode;
        this.endpointPrefix = endpointPrefix;
        this.path = path;
    }

    public String title() { return title; }
    public String description() { return description; }
    public String skillName() { return skillName; }
    public String skillCode() { return skillCode; }
    public String path() { return path; }

    /** 普通业务技能返回 null，仍走原有角色授权。 */
    public static SystemFeature forSkill(String code) {
        for (var feature : values()) if (feature.skillCode.equals(code)) return feature;
        return null;
    }

    /** 保留整个前缀，新增管理动作也须受同一权限约束。 */
    public static SystemFeature forEndpoint(String code) {
        if (code != null) for (var feature : values()) if (code.startsWith(feature.endpointPrefix)) return feature;
        return null;
    }
}
