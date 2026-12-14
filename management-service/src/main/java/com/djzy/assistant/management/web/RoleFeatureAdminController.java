package com.djzy.assistant.management.web;

import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.RoleFeatureAdminService;
import com.djzy.assistant.management.service.RoleFeatureAdminService.Grant;
import java.util.List;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 普通技能授权与功能授权分开管理。内置技能的可见性始终由当前功能授权派生。 */
@RestController
@RequestMapping("/v1/admin/role-feature")
public class RoleFeatureAdminController {
    private final CurrentUserService users;
    private final RoleFeatureAdminService service;

    public RoleFeatureAdminController(CurrentUserService users, RoleFeatureAdminService service) {
        this.users = users;
        this.service = service;
    }

    @GetMapping
    public List<Grant> list(@RequestParam("roleCode") String role,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        users.requireAdmin(authorization);
        return service.list(role);
    }

    public record Change(String roleCode, SystemFeature featureCode, Boolean enabled) {}

    @PutMapping
    public Grant set(@RequestBody Change input,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId) {
        var admin = users.requireAdmin(authorization);
        if (input.featureCode() == null || input.enabled() == null)
            throw new IllegalArgumentException("请选择功能和授权状态");
        return service.set(input.roleCode(), input.featureCode(), input.enabled(), admin.userId(), requestId);
    }
}
