package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeDirectoryAdmin;
import com.djzy.assistant.management.service.KnowledgeDocumentService;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/v1/admin/knowledge/{code}/sources")
public class KnowledgeDirectoryController {
    private final CurrentUserService users;
    private final KnowledgeDirectoryAdmin directories;
    private final KnowledgeSourceAccess knowledge;
    private final KnowledgeDocumentService documents;
    public KnowledgeDirectoryController(CurrentUserService users,KnowledgeDirectoryAdmin directories,KnowledgeSourceAccess knowledge,KnowledgeDocumentService documents) {
        this.users=users; this.directories=directories; this.knowledge=knowledge; this.documents=documents;
    }
    @GetMapping public List<Map<String,Object>> list(@PathVariable String code,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return directories.list(code);
    }
    @PostMapping public Map<String,UUID> create(@PathVariable String code,@RequestBody KnowledgeDirectoryAdmin.Input input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        return Map.of("id",directories.create(code,input,users.requireAdmin(auth).userId()));
    }
    @PutMapping("/{sourceId}") public Map<String,Boolean> update(@PathVariable String code,@PathVariable UUID sourceId,@RequestBody KnowledgeDirectoryAdmin.Input input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); directories.update(code,sourceId,input); return Map.of("saved",true);
    }
    public record ScanRequest(long revision) {}
    @PostMapping("/{sourceId}/scan") public Map<String,List<KnowledgeDirectoryAdmin.Entry>> scan(@PathVariable String code,@PathVariable UUID sourceId,@RequestBody ScanRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); if(input==null || input.revision()<1) throw new IllegalArgumentException("缺少来源配置版本");
        return Map.of("entries",directories.compare(code,sourceId,input.revision(),knowledge.scanDirectory(code,sourceId,input.revision())));
    }
    public record ImportRequest(String relativePath,long revision) {}
    @PostMapping("/{sourceId}/import") public KnowledgeDocumentService.Document importFile(@PathVariable String code,@PathVariable UUID sourceId,
            @RequestBody ImportRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) throws IOException {
        String user=users.requireAdmin(auth).userId();
        if(input==null || input.revision()<1 || input.relativePath()==null || input.relativePath().isBlank()) throw new IllegalArgumentException("缺少文件路径或来源配置版本");
        String relative=input.relativePath().replace('\\','/');
        String name=relative.substring(relative.lastIndexOf('/')+1);
        try(var file=knowledge.openDirectoryFile(code,sourceId,input.revision(),relative)) {
            return documents.importDirectoryFile(code,new StreamFile(name,file.sizeBytes(),file.stream()),user,sourceId,relative,input.revision(),file.modifiedMillis());
        }
    }
    public record ReplaceRequest(String relativePath,long revision,UUID documentId) {}
    @PostMapping("/{sourceId}/replace") public Map<String,Object> replaceFromDirectory(@PathVariable String code,@PathVariable UUID sourceId,
            @RequestBody ReplaceRequest input,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) throws IOException {
        String user=users.requireAdmin(auth).userId();
        if(input==null || input.revision()<1 || input.relativePath()==null || input.relativePath().isBlank() || input.documentId()==null)
            throw new IllegalArgumentException("缺少文件、资料或来源配置版本");
        String relative=input.relativePath().replace('\\','/');
        directories.requireReplacementMapping(code,sourceId,input.revision(),relative,input.documentId());
        String name=relative.substring(relative.lastIndexOf('/')+1);
        KnowledgeDocumentService.Document document;
        try(var file=knowledge.openDirectoryFile(code,sourceId,input.revision(),relative)) {
            document=documents.replaceFromDirectory(code,input.documentId(),new StreamFile(name,file.sizeBytes(),file.stream()),user,sourceId,relative,input.revision(),file.modifiedMillis());
        }
        boolean checked;
        try { knowledge.activateVersion(code,document.id()); checked=true; }
        catch(RuntimeException e) { checked=false; }
        return Map.of("document",document,"activationChecked",checked);
    }
    private record StreamFile(String fileName,long size,InputStream stream) implements MultipartFile {
        @Override public String getName() { return "file"; }
        @Override public String getOriginalFilename() { return fileName; }
        @Override public String getContentType() { return "application/octet-stream"; }
        @Override public boolean isEmpty() { return size==0; }
        @Override public long getSize() { return size; }
        @Override public byte[] getBytes() throws IOException { throw new IOException("目录文件必须流式读取"); }
        @Override public InputStream getInputStream() { return stream; }
        @Override public void transferTo(File dest) throws IOException { throw new IOException("不支持直接转存目录文件"); }
    }
}
