package com.djzy.assistant.management.web;

import com.djzy.assistant.common.identity.UserIdentity;
import com.djzy.assistant.management.repo.ApiAdminRepository.EndpointStatus;
import com.djzy.assistant.management.service.ApiAdminService;
import com.djzy.assistant.management.service.CurrentUserService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(path = "/v1/admin/api", produces = MediaType.APPLICATION_JSON_VALUE)
public class ApiAdminController {
    private final ApiAdminService adminService;
    private final CurrentUserService currentUserService;

    public ApiAdminController(ApiAdminService adminService, CurrentUserService currentUserService) {
        this.adminService = adminService;
        this.currentUserService = currentUserService;
    }

    @GetMapping
    public List<EndpointStatus> list(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        currentUserService.requireAdmin(authorization);
        return adminService.list();
    }

    @PutMapping("/{endpointCode}/enabled")
    public EndpointStatus setEnabled(@PathVariable String endpointCode, @RequestParam boolean enabled,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization,
            @RequestHeader(value = "X-Request-Id", required = false) String requestId) {
        UserIdentity admin = currentUserService.requireAdmin(authorization);
        String id = requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId;
        return adminService.setEnabled(endpointCode, enabled, admin.userId(), id);
    }
}
