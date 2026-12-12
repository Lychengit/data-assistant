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

/** Internal servlet follows the same separately signed boundary as PageIndexSource. */
@Configuration
public class KnowledgeDeletionEndpoint {
    public record DeleteRequest(String library, UUID documentId, Boolean versionOnly, String userId) {}
    @Bean ServletRegistrationBean<HttpServlet> documentDeletionServlet(KnowledgeDeletion deletion,ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
                DeleteRequest body;
                try { body=mapper.readValue(request.getInputStream(),DeleteRequest.class); }
                catch(IOException e) { response.sendError(400); return; }
                if(body==null || body.library()==null || body.documentId()==null || body.versionOnly()==null) { response.sendError(400); return; }
                try {
                    deletion.submitManual(body.library(),body.documentId(),body.versionOnly(),body.userId());
                    response.setStatus(202);
                    response.setContentType("application/json");
                    mapper.writeValue(response.getOutputStream(),Map.of("status","accepted"));
                } catch(KnowledgeDocuments.Conflict e) { response.sendError(409); }
                catch(IllegalArgumentException e) { response.sendError(400); }
                catch(Exception e) { response.sendError(500); }
            }
        },"/internal/document-delete");
    }
}
