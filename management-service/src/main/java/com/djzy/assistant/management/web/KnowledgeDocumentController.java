package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.KnowledgeDocumentService;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import com.fasterxml.jackson.databind.JsonNode;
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
    @GetMapping public JsonNode list(@PathVariable String code,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return knowledge.documents(code);
    }
    @GetMapping("/tasks") public JsonNode tasks(@PathVariable String code,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return knowledge.activeTasks(code);
    }

    public record CleanupRequest(long taskId, UUID executionId) {}

    @PostMapping("/{id}/recheck-cleanup")
    public JsonNode recheckCleanup(@PathVariable String code, @PathVariable UUID id, @RequestBody CleanupRequest request,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        var user = users.requireAdmin(auth);
        if (request.taskId() < 1 || request.executionId() == null) throw new IllegalArgumentException("请选择待核实任务");
        return knowledge.recheckCleanup(code, id, request.taskId(), request.executionId(), user.userId());
    }
    @PostMapping(consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public JsonNode upload(@PathVariable String code,
            @RequestPart("file") MultipartFile file, @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth,
            @org.springframework.web.bind.annotation.RequestParam(required=false) UUID operationId) throws IOException {
        return documents.upload(code,null,file,users.requireAdmin(auth).userId(),operationId);
    }
    @PostMapping(value="/{id}/replace",consumes=MediaType.MULTIPART_FORM_DATA_VALUE) public java.util.Map<String,Object> replace(@PathVariable String code,
            @PathVariable UUID id,@RequestPart("file") MultipartFile file,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth,
            @org.springframework.web.bind.annotation.RequestParam(required=false) UUID operationId,
            @org.springframework.web.bind.annotation.RequestParam(defaultValue="false") boolean acceptArchiveOnly) throws IOException {
        var document=documents.upload(code,id,file,users.requireAdmin(auth).userId(),operationId,acceptArchiveOnly);
        return java.util.Map.of("document",document);
    }
    @PostMapping("/{id}/activate-version") public java.util.Map<String,Boolean> activateVersion(@PathVariable String code,@PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth); return java.util.Map.of("activated",knowledge.activateVersion(code,id));
    }
    public record ReprocessRequest(String kind) {}
    @PostMapping("/{id}/reprocess") @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public java.util.Map<String,String> reprocess(@PathVariable String code,@PathVariable UUID id,
            @RequestBody ReprocessRequest request,@RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        String user = users.requireAdmin(auth).userId();
        if(request==null || request.kind()==null || !java.util.Set.of("full","relation","document").contains(request.kind())) throw new IllegalArgumentException("处理方式无效");
        knowledge.reprocessDocument(code,id,request.kind(),user); return java.util.Map.of("status","accepted");
    }
    @PostMapping("/{id}/retry") public java.util.Map<String,Boolean> retry(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        knowledge.retry(code,id,"PARSE",users.requireAdmin(auth).userId()); return java.util.Map.of("accepted",true);
    }
    @DeleteMapping("/{id}") @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public java.util.Map<String,String> delete(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        knowledge.deleteDocument(code,id,false,users.requireAdmin(auth).userId());
        return java.util.Map.of("status","accepted");
    }
    @DeleteMapping("/{id}/version") @ResponseStatus(org.springframework.http.HttpStatus.ACCEPTED)
    public java.util.Map<String,String> deleteVersion(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        knowledge.deleteDocument(code,id,true,users.requireAdmin(auth).userId());
        return java.util.Map.of("status","accepted");
    }
    @PostMapping("/{id}/retry-document-index") public java.util.Map<String,Boolean> retryDocumentIndex(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        knowledge.retry(code,id,"DOCUMENT",users.requireAdmin(auth).userId()); return java.util.Map.of("accepted",true);
    }
    @PostMapping("/{id}/retry-relation-index") public java.util.Map<String,Boolean> retryRelationIndex(@PathVariable String code, @PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        knowledge.retry(code,id,"RELATION",users.requireAdmin(auth).userId()); return java.util.Map.of("accepted",true);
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
