package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import com.fasterxml.jackson.core.JsonProcessingException;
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
public class KnowledgeDocumentEndpoint {
    public record LibraryRequest(String library) {}
    public record DeleteLibraryRequest(String library, long revision, String userId) {}
    public record RetryRequest(String library, UUID documentId, KnowledgeDocuments.Retry part, String userId) {}
    public record CleanupRequest(String library, UUID documentId, long taskId, UUID executionId, String userId) {}

    @Bean
    ServletRegistrationBean<HttpServlet> documentManagementServlet(KnowledgeDocuments documents, KnowledgeLibraryLifecycle libraries,
            KnowledgeDocumentMaintenance maintenance, ObjectMapper mapper) {
        return new ServletRegistrationBean<>(new HttpServlet() {
            @Override
            protected void doPost(HttpServletRequest request, HttpServletResponse response) throws IOException {
                String path = String.valueOf(request.getPathInfo());
                Object body;
                try {
                    body = switch (path) {
                        case "/list" -> documents.list(read(request, LibraryRequest.class).library());
                        case "/tasks" -> documents.activeTasks(read(request, LibraryRequest.class).library());
                        case "/recheck-cleanup" -> {
                            var command = read(request, CleanupRequest.class);
                            yield maintenance.reviewCleanup(command.library(), command.documentId(), command.taskId(), command.executionId(), command.userId());
                        }
                        case "/delete-library" -> {
                            var command = read(request, DeleteLibraryRequest.class);
                            libraries.requestDeletion(command.library(), command.revision(), command.userId());
                            yield Map.of("accepted", true);
                        }
                        case "/begin-upload" -> {
                            var upload = read(request, KnowledgeUpload.class);
                            documents.beginUpload(upload);
                            yield Map.of("attemptId", upload.attemptId());
                        }
                        case "/register" -> documents.registerUpload(read(request, KnowledgeUpload.class));
                        case "/registration" -> documents.registeredUpload(read(request, KnowledgeUpload.class));
                        case "/import-directory" -> documents.importDirectory(read(request, KnowledgeDocuments.DirectoryImport.class));
                        case "/directory-registration" -> documents.registeredDirectory(read(request, KnowledgeDocuments.DirectoryImport.class));
                        case "/retry" -> {
                            var input = read(request, RetryRequest.class);
                            documents.retry(input.library(), input.documentId(), input.part(), input.userId());
                            yield Map.of("accepted", true);
                        }
                        default -> null;
                    };
                } catch (KnowledgeDocuments.RegistrationIdConflict e) {
                    write(response, 409, Map.of("error", e.getMessage()));
                    return;
                } catch (KnowledgeDocuments.Conflict e) {
                    write(response, 409, rejected(path, e.getMessage()));
                    return;
                } catch (IllegalArgumentException | JsonProcessingException e) {
                    write(response, 400, rejected(path, "资料请求无效或状态已变化"));
                    return;
                }
                if (body == null) response.setStatus(404);
                else write(response, 200, body);
            }

            private <T> T read(HttpServletRequest request, Class<T> type) throws IOException {
                T input = mapper.readValue(request.getInputStream(), type);
                if (input == null) throw new IllegalArgumentException("缺少请求数据");
                return input;
            }

            private Map<String,Object> rejected(String path, String reason) {
                return "/register".equals(path) ? Map.of("error", reason, "registrationRejected", true) : Map.of("error", reason);
            }

            private void write(HttpServletResponse response, int status, Object body) throws IOException {
                response.setStatus(status);
                response.setContentType("application/json");
                mapper.writeValue(response.getOutputStream(), body);
            }
        }, "/internal/documents/*");
    }
}
