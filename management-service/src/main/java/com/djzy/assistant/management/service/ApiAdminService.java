package com.djzy.assistant.management.service;

import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.management.repo.ApiAdminRepository;
import com.djzy.assistant.management.repo.ApiAdminRepository.EndpointStatus;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 管理接口启停；接口定义由业务服务代码维护。 */
@Service
public class ApiAdminService {
    private final ApiAdminRepository repository;
    private final ConfigAuditWriter auditWriter;

    public ApiAdminService(ApiAdminRepository repository, ConfigAuditWriter auditWriter) {
        this.repository = repository;
        this.auditWriter = auditWriter;
    }

    public List<EndpointStatus> list() {
        return repository.list();
    }

    @Transactional
    public EndpointStatus setEnabled(String endpointCode, boolean enabled, String who, String requestId) {
        if (endpointCode == null || !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            throw new IllegalArgumentException("接口编码不合法");
        }
        EndpointStatus before = repository.lockByCode(endpointCode)
                .orElseThrow(() -> new IllegalArgumentException("接口未注册：" + endpointCode));
        if (before.enabled() == enabled) return before;
        if (!repository.setEnabled(endpointCode, enabled)) throw new IllegalStateException("接口状态更新失败");
        EndpointStatus after = new EndpointStatus(before.endpointCode(), before.service(), enabled);
        auditWriter.write(new ConfigAuditEntry(who, "api", "sys_api:" + endpointCode,
                Map.of("endpointCode", endpointCode, "enabled", before.enabled()),
                Map.of("endpointCode", endpointCode, "enabled", enabled), requestId, Instant.now()));
        return after;
    }
}
