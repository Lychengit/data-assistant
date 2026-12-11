package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeAdminService;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/knowledge")
public class KnowledgeAdminController {
    private final CurrentUserService users;
    private final KnowledgeAdminService service;
    private final KnowledgeSourceAccess sources;
    public KnowledgeAdminController(CurrentUserService users, KnowledgeAdminService service, KnowledgeSourceAccess sources) {
        this.users=users; this.service=service; this.sources=sources;
    }
    @GetMapping public List<KnowledgeAdminService.Library> list(@RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        users.requireAdmin(auth); return service.list();
    }
    @GetMapping("/{code}") public KnowledgeAdminService.Library detail(@PathVariable String code,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        users.requireAdmin(auth);
        return service.detail(code);
    }
    @PostMapping @ResponseStatus(org.springframework.http.HttpStatus.CREATED)
    public KnowledgeAdminService.Library create(@RequestBody KnowledgeAdminService.Input input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        var admin = users.requireAdmin(auth);
        return service.save("kb-" + UUID.randomUUID(), input, admin.userId(), UUID.randomUUID().toString());
    }
    @PutMapping("/{code}") public KnowledgeAdminService.Library save(@PathVariable String code, @RequestBody KnowledgeAdminService.Input input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth,
            @RequestHeader(value="X-Request-Id", required=false) String requestId) {
        var admin=users.requireAdmin(auth);
        return service.save(code, input, admin.userId(), requestId == null || requestId.isBlank() ? UUID.randomUUID().toString() : requestId);
    }
    public record Archive(boolean archived, long revision) {}
    @PutMapping("/{code}/archive") public KnowledgeAdminService.Library archive(@PathVariable String code, @RequestBody Archive input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        return service.archive(code, input.revision(), input.archived(), users.requireAdmin(auth).userId(), UUID.randomUUID().toString());
    }
    @DeleteMapping("/{code}")
    @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public java.util.Map<String,String> delete(@PathVariable String code, @RequestParam long revision,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION, required=false) String auth) {
        var admin = users.requireAdmin(auth);
        sources.deleteLibrary(code, revision, admin.userId());
        return java.util.Map.of("status", "accepted");
    }
}
