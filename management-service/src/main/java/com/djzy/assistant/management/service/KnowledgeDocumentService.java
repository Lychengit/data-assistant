package com.djzy.assistant.management.service;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class KnowledgeDocumentService {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentService.class);
    private final JdbcTemplate jdbc;
    private final ObjectStorage storage;
    private final KnowledgeVersionMapper versions;
    private final TransactionTemplate registration;

    public KnowledgeDocumentService(JdbcTemplate jdbc, ObjectStorage storage, KnowledgeVersionMapper versions,
            PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.storage = storage;
        this.versions = versions;
        this.registration = new TransactionTemplate(transactionManager);
    }

    public record Document(UUID id, String libraryCode, String fileName, long sizeBytes, String status, String failureReason,
            String relationStatus, String relationFailureReason, String documentIndexStatus, String documentIndexFailureReason,
            String deletionState, String deletionFailureReason, UUID documentGroupId, int versionNo, String versionState,
            String reprocessState, String reprocessKind, String reprocessFailureReason, String historicalIndexCleanupState, String historicalIndexCleanupError, UUID directorySourceId, String directoryRootPath, String directoryRelativePath, String createdAt) {}
    public record Download(Document document, InputStream stream) {}

    public List<java.util.Map<String,Object>> activeTasks(String libraryCode) {
        requireLibrary(libraryCode);
        return versions.activeTasks(libraryCode);
    }

    public List<Document> list(String libraryCode) {
        requireLibrary(libraryCode);
        return jdbc.query("SELECT id,library_code,file_name,size_bytes,status,failure_reason,relation_status,relation_failure_reason,document_index_status,document_index_failure_reason,deletion_state,deletion_failure_reason,document_group_id,version_no,version_state,reprocess_state,reprocess_kind,reprocess_failure_reason,historical_index_cleanup_state,historical_index_cleanup_error,directory_source_id,directory_root_path,directory_relative_path,created_at FROM knowledge_document WHERE library_code=? AND deletion_state<>'deleted' ORDER BY created_at DESC,id",
                (rs,n) -> new Document((UUID)rs.getObject("id"),rs.getString("library_code"),rs.getString("file_name"),
                        rs.getLong("size_bytes"),rs.getString("status"),rs.getString("failure_reason"),rs.getString("relation_status"),
                        rs.getString("relation_failure_reason"),rs.getString("document_index_status"),rs.getString("document_index_failure_reason"),rs.getString("deletion_state"),rs.getString("deletion_failure_reason"),(UUID)rs.getObject("document_group_id"),rs.getInt("version_no"),rs.getString("version_state"),rs.getString("reprocess_state"),rs.getString("reprocess_kind"),rs.getString("reprocess_failure_reason"),rs.getString("historical_index_cleanup_state"),rs.getString("historical_index_cleanup_error"),(UUID)rs.getObject("directory_source_id"),rs.getString("directory_root_path"),rs.getString("directory_relative_path"),rs.getTimestamp("created_at").toInstant().toString()), libraryCode);
    }

    public Document upload(String libraryCode, MultipartFile file, String user) throws IOException {
        return storeAndRegister(libraryCode, null, file, user, null);
    }

    public Document replace(String libraryCode, UUID activeId, MultipartFile file, String user) throws IOException {
        if (activeId == null) throw new IllegalArgumentException("缺少待替换资料编号");
        return storeAndRegister(libraryCode, activeId, file, user, null);
    }

    public Document importDirectoryFile(String libraryCode, MultipartFile file, String user, UUID sourceId,
            String relative, long revision, long modified) throws IOException {
        return storeAndRegister(libraryCode, null, file, user, new DirectoryImport(sourceId, relative, revision, modified));
    }

    public Document replaceFromDirectory(String libraryCode, UUID activeId, MultipartFile file, String user, UUID sourceId,
            String relative, long revision, long modified) throws IOException {
        if (activeId == null) throw new IllegalArgumentException("缺少待替换资料编号");
        return storeAndRegister(libraryCode, activeId, file, user, new DirectoryImport(sourceId, relative, revision, modified));
    }

    private record DirectoryImport(UUID sourceId, String relative, long revision, long modified) {}

    private Document storeAndRegister(String libraryCode, UUID activeId, MultipartFile file, String user,
            DirectoryImport source) throws IOException {
        requireLibrary(libraryCode);
        if (file == null || file.isEmpty()) throw new IllegalArgumentException("请选择非空文件");
        String original = file.getOriginalFilename();
        if (original == null) throw new IllegalArgumentException("缺少文件名");
        String normalized = original.replace('\\','/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (name.isBlank() || name.length() > 255 || name.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("文件名无效");
        UUID id = UUID.randomUUID();
        String key = "knowledge-documents/" + id;
        long size = file.getSize();
        boolean stored = false;
        // Before the transaction callback starts, this request cannot have registered the object.
        var completion = new AtomicInteger(TransactionSynchronization.STATUS_ROLLED_BACK);
        try {
            try (InputStream in = file.getInputStream()) {
                stored = storage.putStreamIfAbsent(key, in, size);
                if (!stored) throw new IllegalStateException("文件存储冲突");
            }
            return registration.execute(transaction -> {
                completion.set(TransactionSynchronization.STATUS_UNKNOWN);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        completion.set(status);
                    }
                });
                return registerStoredDocument(libraryCode, activeId, user, source, name, id, key, size);
            });
        } finally {
            if (stored && completion.get() == TransactionSynchronization.STATUS_ROLLED_BACK) {
                try { storage.delete(key); }
                catch (RuntimeException e) { log.error("资料登记失败后清理对象失败，documentId={}", id, e); }
            } else if (stored && completion.get() == TransactionSynchronization.STATUS_UNKNOWN) {
                log.warn("资料上传事务结果未知，保留原文件供核实，documentId={} storageKey={}", id, key);
            }
        }
    }

    private Document registerStoredDocument(String libraryCode, UUID activeId, String user, DirectoryImport source,
            String name, UUID id, String key, long size) {
        UUID group = null;
        if (activeId != null) {
            String groupValue = versions.lockActive(libraryCode, activeId);
            if (groupValue == null) throw new IllegalArgumentException("资料已变化，请刷新后重试");
            group = UUID.fromString(groupValue);
            if (versions.hasDocumentTasks(activeId)) throw new KnowledgeBusyException();
            if (versions.stagedCount(group) != 0) throw new IllegalArgumentException("已有待处理的新版本，请先处理该版本");
        }
        jdbc.update("INSERT INTO knowledge_document(id,library_code,file_name,size_bytes,storage_key,status,created_by,document_group_id) VALUES (?,?,?,?,?,'stored',?,?)",
                id, libraryCode, name, size, key, user, id);
        if (group != null && versions.stage(id, group, versions.nextVersion(group)) != 1)
            throw new IllegalStateException("无法创建新版本");
        if (source != null && versions.attachDirectorySource(id, source.sourceId(), source.relative(), source.revision(), source.modified()) != 1)
            throw new DirectorySourceException("来源配置已变化，请重新扫描后导入");
        versions.enqueueParse(id, user);
        return find(libraryCode, id);
    }

    @Transactional
    public List<UUID> prepareGroupDeletion(String libraryCode,UUID id) {
        String groupValue=versions.findGroup(libraryCode,id);
        if(groupValue==null) throw new IllegalArgumentException("资料不存在");
        UUID group=UUID.fromString(groupValue);
        if(versions.lockGroupMembers(libraryCode,group).isEmpty()) throw new IllegalArgumentException("资料不存在");
        if(versions.hasGroupTasks(libraryCode,group)) throw new KnowledgeBusyException();
        versions.markGroupDeleting(libraryCode,group);
        return versions.deletionTargets(libraryCode,group).stream().map(UUID::fromString).toList();
    }

    @Transactional
    public void prepareVersionDeletion(String libraryCode,UUID id) {
        if(versions.lockDocument(libraryCode,id)==null) throw new IllegalArgumentException("资料不存在");
        if(versions.hasDocumentTasks(id)) throw new KnowledgeBusyException();
        if(versions.markNoncurrentDeleting(libraryCode,id)!=1)
            throw new IllegalArgumentException("只能单独移除待切换或历史版本");
    }

    public Document findById(UUID id) {
        var rows=jdbc.query("SELECT id,library_code,file_name,size_bytes,status,failure_reason,relation_status,relation_failure_reason,document_index_status,document_index_failure_reason,deletion_state,deletion_failure_reason,document_group_id,version_no,version_state,reprocess_state,reprocess_kind,reprocess_failure_reason,historical_index_cleanup_state,historical_index_cleanup_error,directory_source_id,directory_root_path,directory_relative_path,created_at FROM knowledge_document WHERE id=?",
                (rs,n) -> new Document((UUID)rs.getObject("id"),rs.getString("library_code"),rs.getString("file_name"),rs.getLong("size_bytes"),
                        rs.getString("status"),rs.getString("failure_reason"),rs.getString("relation_status"),rs.getString("relation_failure_reason"),
                        rs.getString("document_index_status"),rs.getString("document_index_failure_reason"),rs.getString("deletion_state"),rs.getString("deletion_failure_reason"),(UUID)rs.getObject("document_group_id"),rs.getInt("version_no"),rs.getString("version_state"),rs.getString("reprocess_state"),rs.getString("reprocess_kind"),rs.getString("reprocess_failure_reason"),rs.getString("historical_index_cleanup_state"),rs.getString("historical_index_cleanup_error"),(UUID)rs.getObject("directory_source_id"),rs.getString("directory_root_path"),rs.getString("directory_relative_path"),rs.getTimestamp("created_at").toInstant().toString()),id);
        return rows.stream().findFirst().orElse(null);
    }
    public Download download(String libraryCode, UUID id) {
        Document document = find(libraryCode,id);
        String key = jdbc.queryForObject("SELECT storage_key FROM knowledge_document WHERE library_code=? AND id=?",String.class,libraryCode,id);
        return new Download(document,storage.openStream(key).orElseThrow(() -> new IllegalStateException("原文件暂不可用")));
    }
    public Download structure(String libraryCode, UUID id) {
        Document document = find(libraryCode,id);
        String key = jdbc.queryForObject("SELECT parsed_storage_key FROM knowledge_document WHERE library_code=? AND id=?",String.class,libraryCode,id);
        if (key == null || !"parsed".equals(document.status())) throw new IllegalArgumentException("资料尚未解析完成");
        return new Download(document,storage.openStream(key).orElseThrow(() -> new IllegalStateException("解析结果暂不可用")));
    }
    @Transactional
    public void retry(String libraryCode, UUID id) {
        int changed=jdbc.update("UPDATE knowledge_document SET status='stored',failure_reason=NULL WHERE library_code=? AND id=? AND deletion_state='active' AND reprocess_state='idle' AND version_state IN ('active','staged') AND status='failed'",libraryCode,id);
        if (changed!=1) throw new IllegalArgumentException("资料不存在或当前状态不支持重试");
        if(versions.enqueueParse(id,null)!=1) throw new IllegalStateException("无法创建解析任务");
    }
    public void retryDocumentIndex(String libraryCode, UUID id) {
        int changed=versions.retryIndex(libraryCode,id,false);
        if(changed!=1) throw new IllegalArgumentException("资料不存在或当前状态不支持文档索引重试");
    }
    public void retryRelationIndex(String libraryCode, UUID id) {
        int changed=versions.retryIndex(libraryCode,id,true);
        if(changed!=1) throw new IllegalArgumentException("资料不存在或当前状态不支持关系索引重试");
    }
    private Document find(String libraryCode, UUID id) {
        var rows = jdbc.query("SELECT id,library_code,file_name,size_bytes,status,failure_reason,relation_status,relation_failure_reason,document_index_status,document_index_failure_reason,deletion_state,deletion_failure_reason,document_group_id,version_no,version_state,reprocess_state,reprocess_kind,reprocess_failure_reason,historical_index_cleanup_state,historical_index_cleanup_error,directory_source_id,directory_root_path,directory_relative_path,created_at FROM knowledge_document WHERE library_code=? AND id=? AND deletion_state='active'",
                (rs,n) -> new Document((UUID)rs.getObject("id"),rs.getString("library_code"),rs.getString("file_name"),
                        rs.getLong("size_bytes"),rs.getString("status"),rs.getString("failure_reason"),rs.getString("relation_status"),
                        rs.getString("relation_failure_reason"),rs.getString("document_index_status"),rs.getString("document_index_failure_reason"),rs.getString("deletion_state"),rs.getString("deletion_failure_reason"),(UUID)rs.getObject("document_group_id"),rs.getInt("version_no"),rs.getString("version_state"),rs.getString("reprocess_state"),rs.getString("reprocess_kind"),rs.getString("reprocess_failure_reason"),rs.getString("historical_index_cleanup_state"),rs.getString("historical_index_cleanup_error"),(UUID)rs.getObject("directory_source_id"),rs.getString("directory_root_path"),rs.getString("directory_relative_path"),rs.getTimestamp("created_at").toInstant().toString()),libraryCode,id);
        return rows.stream().findFirst().orElseThrow(() -> new IllegalArgumentException("资料不存在"));
    }
    private void requireLibrary(String code) {
        if (code == null || jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_library WHERE code=?",Integer.class,code) != 1)
            throw new IllegalArgumentException("知识库不存在");
    }
}
