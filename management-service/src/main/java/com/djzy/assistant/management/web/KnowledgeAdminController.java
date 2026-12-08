package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeAdminService;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/knowledge")
public class KnowledgeAdminController {
    private final CurrentUserService users;
    private final KnowledgeAdminService service;
    public KnowledgeAdminController(CurrentUserService users, KnowledgeAdminService service) { this.users=users; this.service=service; }
    @GetMapping public List<KnowledgeAdminService.Library> list(@RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        users.requireAdmin(auth); return service.list();
    }
    @PutMapping("/{code}") public KnowledgeAdminService.Library save(@PathVariable String code, @RequestBody KnowledgeAdminService.Input input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth,
            @RequestHeader(value="X-Request-Id", required=false) String requestId) {
        var admin=users.requireAdmin(auth);
        return service.save(code, input, admin.userId(), requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId);
    }
}
