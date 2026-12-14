package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RoleFeatureAdminService {
    private final SqlMapper mapper;
    private final ConfigAuditWriter audit;

    public RoleFeatureAdminService(DataSource dataSource, ConfigAuditWriter audit) {
        this.mapper = new SqlMapper(dataSource, RoleFeatureAdminService.class);
        this.audit = audit;
    }

    public record Grant(String roleCode, SystemFeature featureCode, String name, String description,
                        String skillCode, String skillName, boolean enabled) {
        static Grant of(String role, SystemFeature feature, boolean enabled) {
            return new Grant(role, feature, feature.title(), feature.description(), feature.skillCode(),
                    feature.skillName(), enabled);
        }
    }

    private long roleId(String role, boolean lock) {
        return mapper.<Long>list("role", params("code", role, "lock", lock)).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("角色不存在"));
    }

    public List<Grant> list(String role) {
        var enabled = mapper.<String>list("features", params("id", roleId(role, false)));
        return Arrays.stream(SystemFeature.values())
                .map(feature -> Grant.of(role, feature, enabled.contains(feature.name()))).toList();
    }

    /** 授权、撤权引起的计划暂停和审计同一事务提交。重复设置不产生额外记录。 */
    @Transactional
    public Grant set(String role, SystemFeature feature, boolean enabled, String actor, String requestId) {
        var args = params("id", roleId(role, true), "feature", feature.name());
        if (mapper.write(enabled ? "grant" : "revoke", args) == 1) {
            audit.write(new ConfigAuditEntry(actor, "role", "role_feature:" + role + ":" + feature.name(),
                    Map.of("enabled", !enabled), Map.of("enabled", enabled),
                    requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId, Instant.now()));
        }
        return Grant.of(role, feature, enabled);
    }
}
