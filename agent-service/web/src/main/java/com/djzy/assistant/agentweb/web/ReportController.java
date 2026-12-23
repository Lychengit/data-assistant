package com.djzy.assistant.agentweb.web;

import com.djzy.assistant.agentweb.analysis.ReportFiles;
import com.djzy.assistant.agentweb.tool.ToolPlane;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import java.nio.charset.StandardCharsets;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
public final class ReportController {
    private final ReportFiles files;
    private final ToolPlane tools;

    public ReportController(ReportFiles files, ToolPlane tools) {
        this.files = files;
        this.tools = tools;
    }

    @GetMapping("/v1/agent/reports/{id}")
    public ResponseEntity<byte[]> report(@CurrentUser UserContext user, @PathVariable String id) {
        var file = files.download(user.userId(), user.bearerToken(), id, tools);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .header("X-Content-Type-Options", "nosniff")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.attachment().filename(file.filename(), StandardCharsets.UTF_8).build().toString())
                .body(file.bytes());
    }
}
