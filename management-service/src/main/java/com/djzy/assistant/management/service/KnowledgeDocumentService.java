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
        if (library == null || library.isBlank() || file == null || file.isEmpty())
            throw new IllegalArgumentException("请选择知识库和非空文件");
        var upload = new KnowledgeUpload(library, UUID.randomUUID(), replacesDocumentId,
                KnowledgeUpload.fileName(file.getOriginalFilename()), file.getSize(), user);
        // 先以新资料编号写入对象存储。此过程不占用旧版本的数据库行锁。
        String key = KnowledgeUpload.storageKey(upload.documentId());
        boolean stored = false;
        try (var stream = file.getInputStream()) {
            stored = storage.putStreamIfAbsent(key, stream, upload.sizeBytes());
            if (!stored) throw new IllegalStateException("文件存储冲突");
        } catch (IOException | RuntimeException e) {
            if (stored) discard(key, upload.documentId());
            throw e;
        }

        try {
            // 文件落存储后，交给知识库服务登记版本和后续任务。
            return knowledge.register(upload);
        } catch (KnowledgeSourceAccess.RegistrationRejected e) {
            discard(key, upload.documentId());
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

    private void discard(String key, UUID id) {
        try { storage.delete(key); }
        catch (RuntimeException e) { log.warn("未登记原件清理失败 documentId={}", id, e); }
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
