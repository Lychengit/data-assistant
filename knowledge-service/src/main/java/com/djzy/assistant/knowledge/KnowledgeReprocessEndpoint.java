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
public class KnowledgeReprocessEndpoint {
    public record ReprocessRequest(String library,UUID documentId,String kind,String userId) {}
    @Bean ServletRegistrationBean<HttpServlet> documentReprocessServlet(KnowledgeReprocess reprocess,ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
                ReprocessRequest body;
                try { body=mapper.readValue(request.getInputStream(),ReprocessRequest.class); }
                catch(IOException e) { response.sendError(400); return; }
                if(body==null || body.library()==null || body.documentId()==null || body.kind()==null) { response.sendError(400); return; }
                try {
                    reprocess.submit(body.library(),body.documentId(),body.kind(),body.userId());
                    response.setStatus(202);
                    response.setContentType("application/json");
                    mapper.writeValue(response.getOutputStream(),Map.of("status","accepted"));
                } catch(KnowledgeDocuments.Conflict e) { response.sendError(409); }
                catch(IllegalArgumentException e) { response.sendError(400); }
                catch(Exception e) { response.sendError(500); }
            }
        },"/internal/document-reprocess");
    }
}
