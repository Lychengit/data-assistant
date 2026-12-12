package com.djzy.assistant.management.service;

import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Signed calls to the knowledge service for source access and document administration. */
@Service
public class KnowledgeSourceAccess {
    private static final Duration METADATA_TIMEOUT = Duration.ofSeconds(8);
    private static final Duration PROCESSING_TIMEOUT = Duration.ofMinutes(65);
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper mapper;
    private final String base;
    private final String secret;

    public KnowledgeSourceAccess(ObjectMapper mapper, @Value("${management-service.knowledge-url}") String base,
            @Value("${management-service.knowledge-secret:}") String secret) {
        this.mapper = mapper;
        this.base = base.replaceAll("/+$", "");
        this.secret = secret;
    }

    public boolean allowed(String user, String library) {
        var result = responseBody(post("/knowledge/libraries", Map.of("caller", Map.of("userId", user,
                "requestId", UUID.randomUUID().toString()), "args", Map.of()), METADATA_TIMEOUT));
        var rows = result.path("rows");
        if (!rows.isArray()) throw new IllegalStateException("知识库来源授权返回无效");
        for (var row : rows) if (library.equals(row.path("code").asText())) return true;
        return false;
    }

    public void deleteDocument(String library, UUID id, boolean versionOnly, String userId) {
        var response = post("/internal/document-delete",
                Map.of("library", library, "documentId", id, "versionOnly", versionOnly, "userId", userId), METADATA_TIMEOUT);
        requireAccepted(response);
    }

    public boolean activateVersion(String library, UUID id) {
        var result = responseBody(post("/internal/document-version", Map.of("library", library, "documentId", id), METADATA_TIMEOUT))
                .path("activated");
        if (!result.isBoolean()) throw new IllegalStateException("版本切换检查返回无效");
        return result.asBoolean();
    }

    public void reprocessDocument(String library, UUID id, String kind, String userId) {
        var response = post("/internal/document-reprocess",
                Map.of("library", library, "documentId", id, "kind", kind, "userId", userId), METADATA_TIMEOUT);
        requireAccepted(response);
    }

    private void requireAccepted(HttpResponse<String> response) {
        if (response.statusCode() == 409) throw new KnowledgeBusyException();
        if (response.statusCode() == 400) throw new IllegalArgumentException("资料请求无效或状态已变化");
        if (response.statusCode() != 202 || !"accepted".equals(readJson(response).path("status").asText()))
            throw new IllegalStateException("资料操作受理结果暂不可核实，请查看资料状态");
    }

    public JsonNode scanDirectory(String library, UUID sourceId, long revision) {
        try {
            var response = post("/internal/directory/scan", Map.of("library", library, "sourceId", sourceId, "revision", revision),
                    Duration.ofMinutes(2));
            var entries = responseBody(response).path("entries");
            if (!entries.isArray()) throw new IllegalStateException("目录扫描结果无效");
            return entries;
        } catch (RuntimeException e) {
            throw new DirectorySourceException("目录不可访问或来源配置已变化，请检查路径并重新扫描", e);
        }
    }

    public JsonNode documents(String library) {
        return responseBody(post("/internal/documents/list", Map.of("library", library), METADATA_TIMEOUT));
    }

    public JsonNode activeTasks(String library) {
        return responseBody(post("/internal/documents/tasks", Map.of("library", library), METADATA_TIMEOUT));
    }

    public JsonNode recheckCleanup(String library, UUID document, long taskId, UUID execution, String user) {
        return responseBody(post("/internal/documents/recheck-cleanup", Map.of("library", library, "documentId", document,
                "taskId", taskId, "executionId", execution, "userId", user), METADATA_TIMEOUT));
    }

    public void deleteLibrary(String library, long revision, String user) {
        var result = responseBody(post("/internal/documents/delete-library", Map.of("library", library, "revision", revision, "userId", user), METADATA_TIMEOUT));
        if (!result.path("accepted").asBoolean()) throw new IllegalStateException("请刷新核对知识库删除状态");
    }

    public void beginUpload(KnowledgeUpload upload) {
        var body = responseBody(post("/internal/documents/begin-upload", upload, METADATA_TIMEOUT));
        if (!upload.attemptId().toString().equals(body.path("attemptId").asText()))
            throw new IllegalStateException("无法确认上传尝试已登记");
    }

    public JsonNode register(KnowledgeUpload upload) {
        var response = post("/internal/documents/register", upload, Duration.ofSeconds(12));
        var body = readJson(response);
        if ((response.statusCode() == 400 || response.statusCode() == 409)
                && body.path("registrationRejected").asBoolean(false))
            throw new RegistrationRejected(response.statusCode(), body.path("error").asText("资料登记未受理"));
        return registeredDocument(response, body, upload);
    }

    public JsonNode findRegistration(KnowledgeUpload upload) {
        var response = post("/internal/documents/registration", upload, METADATA_TIMEOUT);
        if (response.statusCode() == 404) return null;
        return registeredDocument(response, readJson(response), upload);
    }

    private JsonNode registeredDocument(HttpResponse<String> response, JsonNode body, KnowledgeUpload upload) {
        if (response.statusCode() != 200 || !upload.documentId().toString().equals(body.path("id").asText())
                || !upload.library().equals(body.path("libraryCode").asText()))
            throw new IllegalStateException("资料登记结果暂不可核实");
        return body;
    }

    static class RegistrationRejected extends RuntimeException {
        final int status;
        RegistrationRejected(int status, String message) { super(message); this.status = status; }
    }

    public JsonNode importDirectory(String library, UUID sourceId, long revision, String relativePath,
            UUID replacesDocumentId, String userId, Long sizeBytes, Long modifiedMillis) {
        record Command(String library, UUID documentId, UUID sourceId, long revision, String relativePath,
                UUID replacesDocumentId, String userId, Long sizeBytes, Long modifiedMillis) {}
        var command = new Command(library, UUID.randomUUID(), sourceId, revision, relativePath, replacesDocumentId, userId, sizeBytes, modifiedMillis);
        try {
            var response = post("/internal/documents/import-directory", command, PROCESSING_TIMEOUT);
            if (response.statusCode() == 409)
                throw new DirectorySourceException(readJson(response).path("error").asText("资料来源或状态已变化，请重新扫描"));
            return responseBody(response);
        } catch (IllegalArgumentException | DirectorySourceException e) {
            throw e;
        } catch (RuntimeException e) {
            try {
                var status = post("/internal/documents/directory-registration", command, METADATA_TIMEOUT);
                if (status.statusCode() == 200) return readJson(status);
            } catch (RuntimeException lookupFailure) {
                e.addSuppressed(lookupFailure);
            }
            throw new KnowledgeDocumentService.RegistrationUnknown(command.documentId(), e);
        }
    }

    public void retry(String library, UUID id, String part, String userId) {
        responseBody(post("/internal/documents/retry",
                Map.of("library", library, "documentId", id, "part", part, "userId", userId), METADATA_TIMEOUT));
    }

    private JsonNode responseBody(HttpResponse<String> response) {
        if (response.statusCode() == 409) throw new KnowledgeBusyException();
        if (response.statusCode() == 400) throw new IllegalArgumentException("资料请求无效或状态已变化");
        if (response.statusCode() != 200) throw new IllegalStateException("知识库资料服务不可用");
        return readJson(response);
    }

    private JsonNode readJson(HttpResponse<String> response) {
        try { return mapper.readTree(response.body()); }
        catch (IOException e) { throw new IllegalStateException("知识库资料服务响应不可读", e); }
    }

    private HttpResponse<String> post(String path, Object input, Duration timeout) {
        if (secret == null || secret.isBlank()) throw new IllegalStateException("知识库内部服务未配置");
        try {
            String body = mapper.writeValueAsString(input);
            var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                    .header("Content-Type", "application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(new ServiceCredential("management-service", secret), "POST", path, Map.of(), body).forEach(builder::header);
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("知识库资料请求中断", e);
        } catch (IOException e) {
            throw new IllegalStateException("知识库资料服务不可用", e);
        }
    }
}
