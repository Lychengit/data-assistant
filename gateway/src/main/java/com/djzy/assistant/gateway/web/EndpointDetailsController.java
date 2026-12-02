package com.djzy.assistant.gateway.web;

import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import com.djzy.assistant.gateway.core.InterfaceMetadata;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 当前用户按 code 获取接口说明；每次都重新计算授权。 */
@RestController
public final class EndpointDetailsController {
    private final AuthorizationService authorization;
    private final AuthorizedInterfaceCatalog catalogs;

    public EndpointDetailsController(AuthorizationService authorization, AuthorizedInterfaceCatalog catalogs) {
        this.authorization = authorization;
        this.catalogs = catalogs;
    }

    @PostMapping("/v1/permission/endpoint/resolve")
    public ResponseEntity<Object> resolve(@CurrentUser UserContext user, @RequestBody(required = false) Request request) {
        if (request == null || request.endpointCode() == null
                || !request.endpointCode().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
            return ResponseEntity.badRequest().body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
        }
        try {
            InterfaceMetadata item = catalogs.findAccessible(user, request.endpointCode());
            if (item == null) {
                return ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
            }
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("endpointCode", item.code());
            body.put("name", item.name());
            body.put("summary", item.summary() == null ? "" : item.summary());
            body.put("whenToUse", item.whenToUse() == null ? List.of() : item.whenToUse());
            body.put("whenNotToUse", item.whenNotToUse() == null ? List.of() : item.whenNotToUse());
            body.put("write", item.write());
            body.put("paramSchema", item.paramSchema());
            if (item.resultSchema() != null) body.put("resultSchema", item.resultSchema());
            return ResponseEntity.ok(body);
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    /** 按用户返回精简目录，不返回完整 Schema 或内部路由。 */
    @GetMapping("/v1/permission/catalog")
    public ResponseEntity<Object> catalog(@CurrentUser UserContext user) {
        try {
            List<Map<String, Object>> endpoints = new ArrayList<>();
            Map<String, InterfaceMetadata> accessible = catalogs.accessible(user);
            for (InterfaceMetadata item : accessible.values()) {
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("endpointCode", item.code());
                summary.put("name", item.name());
                summary.put("summary", item.summary() == null ? "" : item.summary());
                summary.put("whenToUse", item.whenToUse() == null ? List.of() : item.whenToUse());
                summary.put("whenNotToUse", item.whenNotToUse() == null ? List.of() : item.whenNotToUse());
                summary.put("write", item.write());
                endpoints.add(summary);
            }
            return ResponseEntity.ok(Map.of("skills", authorization.viewableSkills(user.userId()), "endpoints", endpoints,
                    "skillEndpoints", catalogs.skillEndpoints(user, accessible)));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    public record Request(String endpointCode) {}
}
