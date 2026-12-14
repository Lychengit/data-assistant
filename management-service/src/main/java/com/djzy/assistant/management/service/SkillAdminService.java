package com.djzy.assistant.management.service;

import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.management.repo.SkillRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 已发布技能的查询和启停；创建、编辑及接口绑定由草稿发布负责。 */
@Service
public class SkillAdminService {
    private final SkillRepository repository;
    private final ConfigAuditWriter audit;

    public SkillAdminService(SkillRepository repository, ConfigAuditWriter audit) {
        this.repository = repository;
        this.audit = audit;
    }

    public List<SkillRepository.SkillSummary> listSkills() { return repository.listSkills(); }
    public List<String> listBoundEndpointCodes(String code) { return repository.listBoundEndpointCodes(code); }

    @Transactional
    public boolean setEnabled(String code, boolean enabled, String who, String requestId) {
        if (SystemFeature.forSkill(code) != null) throw new IllegalArgumentException("请通过角色功能权限控制内置技能");
        var before = repository.findSkill(code).orElse(null);
        if (before == null || !before.databaseSkill()) return false;
        boolean updated = repository.setSkillEnabled(code, enabled);
        if (updated) audit.write(new ConfigAuditEntry(who, "skill", "skill:" + code,
                Map.of("status", before.status()), Map.of("status", enabled ? "active" : "disabled"),
                requestId == null ? UUID.randomUUID().toString() : requestId, Instant.now()));
        return updated;
    }
}
