package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeDirectoryAdmin;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/v1/admin/knowledge/{code}/sources")
public class KnowledgeDirectoryController {
    private final CurrentUserService users;
    private final KnowledgeDirectoryAdmin directories;
    private final KnowledgeSourceAccess knowledge;
    public KnowledgeDirectoryController(CurrentUserService users,KnowledgeDirectoryAdmin directories,KnowledgeSourceAccess knowledge) {
        this.users=users; this.directories=directories; this.knowledge=knowledge;
    }
    @GetMapping public List<Map<String,Object>> list(@PathVariable String code, @RequestParam(defaultValue="false") boolean includeRemoved,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return directories.list(code, includeRemoved);
    }
    @PostMapping public Map<String,UUID> create(@PathVariable String code,@RequestBody KnowledgeDirectoryAdmin.Input input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        return Map.of("id",directories.create(code,input,users.requireAdmin(auth).userId()));
    }
    @PutMapping("/{sourceId}") public Map<String,Boolean> update(@PathVariable String code,@PathVariable UUID sourceId,@RequestBody KnowledgeDirectoryAdmin.Input input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); directories.update(code,sourceId,input); return Map.of("saved",true);
    }
    public record ScanRequest(long revision) {}
    @PostMapping("/{sourceId}/restore")
    public Map<String,Boolean> restore(@PathVariable String code, @PathVariable UUID sourceId, @RequestBody ScanRequest input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        directories.restore(code, sourceId, input.revision());
        return Map.of("restored",true);
    }
    @DeleteMapping("/{sourceId}")
    public Map<String,Boolean> remove(@PathVariable String code, @PathVariable UUID sourceId, @RequestParam long revision,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        directories.remove(code,sourceId,revision);
        return Map.of("removed",true);
    }
    @PostMapping("/{sourceId}/scan") public Map<String,List<KnowledgeDirectoryAdmin.Entry>> scan(@PathVariable String code,@PathVariable UUID sourceId,@RequestBody ScanRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); if(input==null || input.revision()<1) throw new IllegalArgumentException("缺少来源配置版本");
        return Map.of("entries",directories.compare(code,sourceId,input.revision(),knowledge.scanDirectory(code,sourceId,input.revision())));
    }
    public record ImportRequest(String relativePath,long revision,Long sizeBytes,Long modifiedMillis) {}
    @PostMapping("/{sourceId}/import") public JsonNode importFile(@PathVariable String code,@PathVariable UUID sourceId,
            @RequestBody ImportRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        String user=users.requireAdmin(auth).userId();
        if(input==null || input.revision()<1 || input.relativePath()==null || input.relativePath().isBlank()) throw new IllegalArgumentException("缺少文件路径或来源配置版本");
        return knowledge.importDirectory(code,sourceId,input.revision(),input.relativePath().replace('\\','/'),null,user,input.sizeBytes(),input.modifiedMillis());
    }
    public record ReplaceRequest(String relativePath,long revision,UUID documentId,Long sizeBytes,Long modifiedMillis) {}
    @PostMapping("/{sourceId}/replace") public Map<String,Object> replaceFromDirectory(@PathVariable String code,@PathVariable UUID sourceId,
            @RequestBody ReplaceRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        String user=users.requireAdmin(auth).userId();
        if(input==null || input.revision()<1 || input.relativePath()==null || input.relativePath().isBlank() || input.documentId()==null)
            throw new IllegalArgumentException("缺少文件、资料或来源配置版本");
        var document=knowledge.importDirectory(code,sourceId,input.revision(),input.relativePath().replace('\\','/'),input.documentId(),user,input.sizeBytes(),input.modifiedMillis());
        return Map.of("document",document);
    }
}
