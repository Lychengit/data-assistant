package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.databind.JsonNode;
import java.io.IOException;
import java.io.InputStream;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

/** Streams browser files into shared storage and serves the existing download routes. */
@Service
public class KnowledgeDocumentService {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentService.class);
    private final SqlMapper sqlMapper;
    private final ObjectStorage storage;
    private final KnowledgeSourceAccess knowledge;

    public KnowledgeDocumentService(DataSource dataSource, ObjectStorage storage, KnowledgeSourceAccess knowledge) {
        this.sqlMapper = new SqlMapper(dataSource, KnowledgeDocumentService.class);
        this.storage = storage;
        this.knowledge = knowledge;
    }

    public record SourceFile(UUID id, String libraryCode, String fileName, long sizeBytes, String status,
            String deletionState, String versionState, String storageKey, String parsedStorageKey) {}
    public record Download(SourceFile document, InputStream stream) {}

    public static final class RegistrationUnknown extends RuntimeException {
        private final UUID documentId;
        RegistrationUnknown(UUID documentId, Throwable cause) {
            super("资料登记结果待确认，请刷新资料列表核对", cause);
            this.documentId = documentId;
        }
        public UUID documentId() { return documentId; }
    }

    public JsonNode upload(String library, UUID replacesDocumentId, MultipartFile file, String user) throws IOException {
        return upload(library, replacesDocumentId, file, user, null);
    }

    public JsonNode upload(String library, UUID replacesDocumentId, MultipartFile file, String user, UUID operation) throws IOException {
        return upload(library, replacesDocumentId, file, user, operation, false);
    }

    public JsonNode upload(String library, UUID replacesDocumentId, MultipartFile file, String user, UUID operation,
            boolean acceptArchiveOnly) throws IOException {
        if (library == null || library.isBlank() || file == null || file.isEmpty())
            throw new IllegalArgumentException("请选择知识库和非空文件");
        String name = KnowledgeUpload.fileName(file.getOriginalFilename());
        if (replacesDocumentId != null && !acceptArchiveOnly && !KnowledgeUpload.supportsIndex(name)) {
            var previous = activeFile(library, replacesDocumentId);
            if (KnowledgeUpload.supportsIndex(previous.fileName()))
                throw new KnowledgeBusyException("新版只支持存档，确认旧版索引将清理后再替换");
        }
        UUID id = operation == null ? UUID.randomUUID() : uploadId(library, replacesDocumentId, file, name, user, operation);
        var upload = new KnowledgeUpload(library, id, replacesDocumentId, name, file.getSize(), user,
                acceptArchiveOnly, UUID.randomUUID());
        if (operation != null) {
            var prior = knowledge.findRegistration(upload);
            if (prior != null) return prior;
        }
        // 同一次操作共用资料编号。每次传输各用自己的对象路径，失败重试不会改写已登记原件。
        knowledge.beginUpload(upload);
        try (var stream = file.getInputStream()) {
            if (!storage.putStreamIfAbsent(upload.objectKey(), stream, upload.sizeBytes()))
                throw new IllegalStateException("文件存储冲突");
        }

        try {
            // 文件落存储后，交给知识库服务登记版本和后续任务。
            return knowledge.register(upload);
        } catch (KnowledgeSourceAccess.RegistrationRejected e) {
            if (e.status == 409) throw new KnowledgeBusyException(e.getMessage());
            throw new IllegalArgumentException(e.getMessage(), e);
        } catch (RuntimeException e) {
            // A lost response says nothing about whether the remote transaction committed.
            try {
                // 发送失败或回执丢失时按相同资料编号回查。查不到时保留原件，等状态可核实。
                var registered = knowledge.findRegistration(upload);
                if (registered != null) return registered;
            } catch (RuntimeException lookupFailure) {
                e.addSuppressed(lookupFailure);
            }
            log.warn("资料登记结果待核实，保留原件 documentId={}", upload.documentId());
            throw new RegistrationUnknown(upload.documentId(), e);
        }
    }

    private static UUID uploadId(String library, UUID replaces, MultipartFile file, String name, String user, UUID operation)
            throws IOException {
        final java.security.MessageDigest digest;
        try {
            digest = java.security.MessageDigest.getInstance("SHA-256");
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("缺少 SHA-256", e);
        }
        // 操作号与用户、库、替换目标、文件名和真实内容共同确定对象 ID。
        try (var input = new java.security.DigestInputStream(file.getInputStream(), digest)) {
            input.transferTo(java.io.OutputStream.nullOutputStream());
        }
        String contentHash = java.util.HexFormat.of().formatHex(digest.digest());
        String identity = String.join("\u0000", operation.toString(), user, library, String.valueOf(replaces), name,
                Long.toString(file.getSize()), contentHash);
        return UUID.nameUUIDFromBytes(identity.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public SourceFile findById(UUID id) {
        return sqlMapper.rows("findSourceFile", params("id", id), rs -> new SourceFile(rs.getObject("id", UUID.class), rs.getString("library_code"),
                rs.getString("file_name"), rs.getLong("size_bytes"), rs.getString("status"), rs.getString("deletion_state"),
                rs.getString("version_state"), rs.getString("storage_key"), rs.getString("parsed_storage_key")))
                .stream().findFirst().orElse(null);
    }

    public Download download(String library, UUID id) {
        var file = activeFile(library, id);
        return new Download(file, storage.openStream(file.storageKey())
                .orElseThrow(() -> new IllegalStateException("原文件暂不可用")));
    }

    public Download structure(String library, UUID id) {
        var file = activeFile(library, id);
        if (!"parsed".equals(file.status()) || file.parsedStorageKey() == null)
            throw new IllegalArgumentException("资料尚未解析完成");
        return new Download(file, storage.openStream(file.parsedStorageKey())
                .orElseThrow(() -> new IllegalStateException("解析结果暂不可用")));
    }

    private SourceFile activeFile(String library, UUID id) {
        var file = findById(id);
        if (file == null || !file.libraryCode().equals(library) || !"active".equals(file.deletionState()))
            throw new IllegalArgumentException("资料不存在");
        return file;
    }
}
