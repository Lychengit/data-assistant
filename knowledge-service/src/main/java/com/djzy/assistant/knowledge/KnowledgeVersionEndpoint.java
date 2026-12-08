package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class KnowledgeVersionEndpoint {
    public record VersionRequest(String library, UUID documentId) {}
    @Bean ServletRegistrationBean<HttpServlet> documentVersionServlet(KnowledgeVersioning versions,ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
                VersionRequest body;
                try { body=mapper.readValue(request.getInputStream(),VersionRequest.class); }
                catch(IOException e) { response.sendError(400); return; }
                if(body==null || body.library()==null || body.documentId()==null) { response.sendError(400); return; }
                try {
                    boolean activated=versions.activateIfReady(body.library(),body.documentId());
                    response.setContentType("application/json");
                    mapper.writeValue(response.getOutputStream(),Map.of("activated",activated));
                } catch(Exception e) { response.sendError(500); }
            }
        },"/internal/document-version");
    }
}
