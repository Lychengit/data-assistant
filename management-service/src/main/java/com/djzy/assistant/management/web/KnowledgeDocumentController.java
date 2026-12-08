package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeDocumentService;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/v1/admin/knowledge/{code}/documents")
public class KnowledgeDocumentController {
    private final CurrentUserService users;
    private final KnowledgeDocumentService documents;
    private final KnowledgeSourceAccess knowledge;
    public KnowledgeDocumentController(CurrentUserService users, KnowledgeDocumentService documents, KnowledgeSourceAccess knowledge) { this.users=users; this.documents=documents; this.knowledge=knowledge; }
    @GetMapping public List<KnowledgeDocumentService.Document> list(@PathVariable String code,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return documents.list(code);
    }
    @GetMapping("/tasks") public List<java.util.Map<String,Object>> tasks(@PathVariable String code,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return documents.activeTasks(code);
    }
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public KnowledgeDocumentService.Document upload(@PathVariable String code,
            @RequestPart("file") MultipartFile file, @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) throws IOException {
        return documents.upload(code,file,users.requireAdmin(auth).userId());
    }
    @PostMapping(value="/{id}/replace",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public java.util.Map<String,Object> replace(@PathVariable String code,
            @PathVariable UUID id,@RequestPart("file") MultipartFile file,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) throws IOException {
        var document=documents.replace(code,id,file,users.requireAdmin(auth).userId());
        boolean checked;
        try { knowledge.activateVersion(code,document.id()); checked=true; }
        catch(RuntimeException e) { checked=false; }
        return java.util.Map.of("document",document,"activationChecked",checked);
    }
    @PostMapping("/{id}/activate-version") public java.util.Map<String,Boolean> activateVersion(@PathVariable String code,@PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return java.util.Map.of("activated",knowledge.activateVersion(code,id));
    }
    public record ReprocessRequest(String kind) {}
    @PostMapping("/{id}/reprocess") public java.util.Map<String,String> reprocess(@PathVariable String code,@PathVariable UUID id,
            @RequestBody ReprocessRequest request,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        if(request==null || request.kind()==null || !java.util.Set.of("full","relation","document").contains(request.kind())) throw new IllegalArgumentException("处理方式无效");
        knowledge.reprocessDocument(code,id,request.kind()); return java.util.Map.of("status","accepted");
    }
    @PostMapping("/{id}/retry") public java.util.Map<String,Boolean> retry(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); documents.retry(code,id); return java.util.Map.of("accepted",true);
    }
    @DeleteMapping("/{id}") public java.util.Map<String,String> delete(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        boolean failed=false;
        for(UUID target:documents.prepareGroupDeletion(code,id)) {
            try { knowledge.deleteDocument(code,target); }
            catch(RuntimeException e) { failed=true; }
        }
        if(failed) throw new IllegalStateException("部分版本删除未完成，请查看状态后重试");
        return java.util.Map.of("status","deleted");
    }
    @DeleteMapping("/{id}/version") public java.util.Map<String,String> deleteVersion(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); documents.prepareVersionDeletion(code,id); knowledge.deleteDocument(code,id);
        return java.util.Map.of("status","deleted");
    }
    @PostMapping("/{id}/retry-document-index") public java.util.Map<String,Boolean> retryDocumentIndex(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); documents.retryDocumentIndex(code,id); return java.util.Map.of("accepted",true);
    }
    @PostMapping("/{id}/retry-relation-index") public java.util.Map<String,Boolean> retryRelationIndex(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); documents.retryRelationIndex(code,id); return java.util.Map.of("accepted",true);
    }
    @GetMapping("/{id}/structure") public ResponseEntity<StreamingResponseBody> structure(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); var result=documents.structure(code,id);
        StreamingResponseBody body = output -> { try (var input=result.stream()) { input.transferTo(output); } };
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body(body);
    }
    @GetMapping("/{id}/content") public ResponseEntity<StreamingResponseBody> download(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        var result=documents.download(code,id);
        StreamingResponseBody body = output -> { try (var input=result.stream()) { input.transferTo(output); } };
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(result.document().sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(result.document().fileName(),StandardCharsets.UTF_8).build().toString())
                .body(body);
    }
}
