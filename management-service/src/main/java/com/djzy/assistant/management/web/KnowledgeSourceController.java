package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.ForbiddenException;
import com.djzy.assistant.management.service.KnowledgeDocumentService;
import com.djzy.assistant.management.service.KnowledgeSourceAccess;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

@RestController
@RequestMapping("/v1/knowledge/sources")
public class KnowledgeSourceController {
    private final CurrentUserService users;
    private final KnowledgeDocumentService documents;
    private final KnowledgeSourceAccess access;
    public KnowledgeSourceController(CurrentUserService users,KnowledgeDocumentService documents,KnowledgeSourceAccess access) {
        this.users=users;this.documents=documents;this.access=access;
    }
    private KnowledgeDocumentService.SourceFile checked(UUID id,String auth) {
        var user=users.requireUser(auth); var doc=documents.findById(id);
        if(doc==null || !access.allowed(user.userId(),doc.libraryCode())) throw new ForbiddenException();
        if(!"active".equals(doc.deletionState())) throw new SourceUnavailableException();
        if("staged".equals(doc.versionState())) throw new ForbiddenException();
        return doc;
    }
    @GetMapping("/{id}") public Map<String,Object> metadata(@PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        var doc=checked(id,auth); return Map.of("documentId",doc.id(),"fileName",doc.fileName(),"sizeBytes",doc.sizeBytes());
    }
    @GetMapping("/{id}/content") public ResponseEntity<StreamingResponseBody> download(@PathVariable UUID id,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        var doc=checked(id,auth); var result=documents.download(doc.libraryCode(),id);
        StreamingResponseBody body=out -> { try(var in=result.stream()) { in.transferTo(out); } };
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM).contentLength(doc.sizeBytes())
                .header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(doc.fileName(),StandardCharsets.UTF_8).build().toString())
                .body(body);
    }
}
