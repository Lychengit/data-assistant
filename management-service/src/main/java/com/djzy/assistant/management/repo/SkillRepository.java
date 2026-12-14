package com.djzy.assistant.management.repo;

import com.djzy.assistant.common.api.SystemFeature;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** 已发布技能和管理员确定的接口绑定。 */
public interface SkillRepository {
    List<SkillSummary> listSkills();
    Optional<SkillSummary> findSkill(String skillCode);
    List<String> listBoundEndpointCodes(String skillCode);
    void publishSkill(String skillCode, String name, String description, String paramSchemaJson, Instant publishedAt);
    void replaceBoundEndpointCodes(String skillCode, List<String> codes, String approvedBy, Instant approvedAt);
    boolean setSkillEnabled(String skillCode, boolean enabled);

    record SkillSummary(String skillCode, String name, String description, String status,
            String latestVersion, String latestStatus, Instant updatedAt, boolean databaseSkill) {
        @JsonProperty("featureCode")
        public SystemFeature featureCode() { return SystemFeature.forSkill(skillCode); }
    }
}
