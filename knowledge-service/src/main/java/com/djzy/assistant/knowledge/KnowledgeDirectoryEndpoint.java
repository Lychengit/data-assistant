package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.channels.Channels;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class KnowledgeDirectoryEndpoint {
    public record DirectoryRequest(String library,UUID sourceId,long revision,String relativePath) {}
    @Bean ServletRegistrationBean<HttpServlet> directoryScanServlet(KnowledgeDirectory directories,ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
                try {
                    var body=mapper.readValue(request.getInputStream(),DirectoryRequest.class);
                    var entries=directories.scan(body.library(),body.sourceId(),body.revision());
                    response.setContentType("application/json");
                    mapper.writeValue(response.getOutputStream(),Map.of("entries",entries));
                } catch(Exception e) { response.sendError(400); }
            }
        },"/internal/directory/scan");
    }
    @Bean ServletRegistrationBean<HttpServlet> directoryReadServlet(KnowledgeDirectory directories,ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override protected void doPost(HttpServletRequest request,HttpServletResponse response) throws IOException {
                DirectoryRequest body;
                try { body=mapper.readValue(request.getInputStream(),DirectoryRequest.class); }
                catch(IOException e) { response.sendError(400); return; }
                KnowledgeDirectory.Opened file;
                try { file=directories.open(body.library(),body.sourceId(),body.revision(),body.relativePath()); }
                catch(Exception e) { response.sendError(400); return; }
                try(file; var stream=Channels.newInputStream(file.channel())) {
                    response.setContentType("application/octet-stream");
                    response.setContentLengthLong(file.sizeBytes());
                    response.setHeader("X-Source-Modified-Millis",Long.toString(file.modifiedMillis()));
                    stream.transferTo(response.getOutputStream());
                }
            }
        },"/internal/directory/read");
    }
}
