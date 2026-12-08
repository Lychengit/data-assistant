package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Streams the trusted index input to the PageIndex service for a running document task. */
@Configuration
public class PageIndexSource {
    private final KnowledgeTaskMapper tasks;
    private final ObjectStorage storage;
    private final ObjectMapper mapper;
    public PageIndexSource(KnowledgeTaskMapper tasks, ObjectStorage storage,ObjectMapper mapper) { this.tasks=tasks; this.storage=storage; this.mapper=mapper; }
    public record SourceRequest(String library, UUID documentId) {}

    @Bean
    ServletRegistrationBean<HttpServlet> pageSourceServlet() {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest http, HttpServletResponse response) throws IOException {
                SourceRequest request;
                try { request=mapper.readValue(http.getInputStream(),SourceRequest.class); }
                catch(IOException e) { response.sendError(400); return; }
                if(request==null || request.library()==null || request.documentId()==null) { response.sendError(400); return; }
                var source=tasks.pageSource(request.library(),request.documentId());
                if(source==null || !(source.get("source_key") instanceof String key)) { response.sendError(404); return; }
                var input=storage.openStream(key);
                if(input.isEmpty()) { response.sendError(404); return; }
                response.setContentType(switch ((String)source.get("content_format")) {
                    case "pdf" -> "application/pdf";
                    case "markdown" -> "text/markdown";
                    case "xmind" -> "application/json";
                    default -> throw new IllegalStateException("未知索引输入格式");
                });
                try(var in=input.get()) { in.transferTo(response.getOutputStream()); }
            }
        },"/internal/page-source");
    }
}
