package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import com.djzy.assistant.common.storage.ObjectStorage;
import java.io.IOException;
import java.nio.channels.Channels;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class KnowledgeDocuments {
    private final KnowledgeDocumentMapper db;
    private final KnowledgeTaskMapper tasks;
    private final KnowledgeVersioning versions;
    private final KnowledgeDirectory directories;
    private final KnowledgeLibraryLifecycle libraries;
    private final ObjectStorage storage;
    private final TransactionTemplate registration;
    private final KnowledgeUploadMapper uploads;

    public KnowledgeDocuments(KnowledgeDocumentMapper db, KnowledgeTaskMapper tasks, KnowledgeVersioning versions,
            KnowledgeDirectory directories, KnowledgeLibraryLifecycle libraries, ObjectStorage storage,
            PlatformTransactionManager transactionManager, KnowledgeUploadMapper uploads) {
        this.db = db;
        this.tasks = tasks;
        this.versions = versions;
        this.directories = directories;
        this.libraries = libraries;
        this.storage = storage;
        this.registration = new TransactionTemplate(transactionManager);
        this.uploads = uploads;
    }

    public record Document(UUID id, String libraryCode, String fileName, long sizeBytes, String status, String failureReason,
            String relationStatus, String relationFailureReason, String documentIndexStatus, String documentIndexFailureReason,
            String deletionState, String deletionFailureReason, UUID documentGroupId, int versionNo, String versionState,
            String reprocessState, String reprocessKind, String reprocessFailureReason, String historicalIndexCleanupState,
            String historicalIndexCleanupError, UUID directorySourceId, String directoryRootPath, String directoryRelativePath,
            Instant createdAt, boolean relationSearchable, boolean documentSearchable, DocumentActions actions) {}

    /** 页面读取当前可执行动作，提交时各写入口仍使用短事务重新核对。 */
    public record DocumentActions(boolean download, boolean replace, boolean retryParse, boolean retryRelation,
            boolean retryDocument, boolean reprocess, boolean rebuildRelation, boolean rebuildDocument,
            boolean resumeReprocess, boolean activate, boolean delete, boolean recheckCleanup) {}

    public record DirectoryImport(String library, UUID documentId, UUID sourceId, long revision, String relativePath,
            UUID replacesDocumentId, String userId, Long sizeBytes, Long modifiedMillis) {
        public DirectoryImport(String library, UUID documentId, UUID sourceId, long revision, String relativePath,
                UUID replacesDocumentId, String userId) {
            this(library, documentId, sourceId, revision, relativePath, replacesDocumentId, userId, null, null);
        }
    }

    public enum Retry { PARSE, RELATION, DOCUMENT }

    public static class Conflict extends RuntimeException {
        public Conflict(String message) { super(message); }
    }

    /** A conflict with a previously used ID never gives the caller permission to remove its object. */
    public static class RegistrationIdConflict extends Conflict {
        public RegistrationIdConflict() { super("资料编号已登记，请核对资料状态"); }
    }

    public List<Document> list(String library) {
        requireLibrary(library);
        return db.list(library);
    }

    public List<Map<String,Object>> activeTasks(String library) {
        requireLibrary(library);
        return db.activeTasks(library);
    }

    public Document registeredUpload(KnowledgeUpload upload) {
        validateUpload(upload);
        return db.registeredUpload(upload);
    }

    public void beginUpload(KnowledgeUpload upload) {
        validateUpload(upload);
        if (upload.attemptId() == null) throw new IllegalArgumentException("缺少上传尝试编号");
        requireLibrary(upload.library());
        uploads.begin(upload, upload.objectKey());
    }

    public Document registerUpload(KnowledgeUpload upload) {
        var existing = registeredUpload(upload);
        // 旧客户端直接读回执。新客户端还要把本次多出来的对象登记为可清理。
        if (existing != null && upload.attemptId() == null) return existing;
        if (existing == null && !storage.exists(upload.objectKey()))
            throw new IllegalStateException("原文件暂不可核实");
        return registerAttempt(upload, null, 0);
    }

    private Document registerAttempt(KnowledgeUpload upload, DirectoryImport source, long modified) {
        if (upload.attemptId() == null)
            return registration.execute(tx -> registerStored(upload, source, modified));
        String key = upload.objectKey();
        try {
            return registration.execute(tx -> {
                // 登记与拒绝共用这一行。已标记可清理的键不能再登记。
                String state = uploads.lockState(upload, key);
                var existing = source == null ? db.registeredUpload(upload) : db.registeredDirectory(source);
                if (!"pending".equals(state)) {
                    if (existing != null) return existing;
                    throw new Conflict("本次上传尝试已结束，请重新上传");
                }
                var document = existing == null ? registerStored(upload, source, modified) : existing;
                if (uploads.hasReference(key)) uploads.registered(upload.attemptId());
                else uploads.reject(upload.attemptId(), key);
                return document;
            });
        } catch (Conflict | IllegalArgumentException e) {
            // 只有明确的业务拒绝经过回滚后才能清理。提交或存储结果未知时保留候选。
            registration.executeWithoutResult(tx -> {
                if ("pending".equals(uploads.lockState(upload, key))) uploads.reject(upload.attemptId(), key);
            });
            throw e;
        }
    }

    public Document registeredDirectory(DirectoryImport source) {
        if (source == null || source.library() == null || source.library().isBlank() || source.documentId() == null
                || source.sourceId() == null || source.revision() < 1
                || source.relativePath() == null || source.relativePath().isBlank())
            throw new IllegalArgumentException("缺少资料来源或配置版本");
        requireUser(source.userId());
        return db.registeredDirectory(source);
    }

    // 通过服务端受管目录打开文件，再按统一存储处理，与浏览器本机目录分开。
    public Document importDirectory(DirectoryImport source) throws IOException {
        var existing = registeredDirectory(source);
        if (existing != null) return existing;
        requireLibrary(source.library());
        String name = KnowledgeUpload.fileName(source.relativePath());
        KnowledgeUpload upload;
        long modified;
        try (var file = openDirectory(source); var stream = Channels.newInputStream(file.channel())) {
            if (source.sizeBytes() != null && source.sizeBytes() != file.sizeBytes()
                    || source.modifiedMillis() != null && source.modifiedMillis() != file.modifiedMillis()) {
                throw new Conflict("文件大小或修改时间已变化，请重新扫描");
            }
            upload = new KnowledgeUpload(source.library(), source.documentId(), source.replacesDocumentId(), name,
                    file.sizeBytes(), source.userId(), false, UUID.randomUUID());
            modified = file.modifiedMillis();
            beginUpload(upload);
            if (!storage.putStreamIfAbsent(upload.objectKey(), stream, upload.sizeBytes()))
                throw new RegistrationIdConflict();
        }
        return registerAttempt(upload, source, modified);
    }

    private KnowledgeDirectory.Opened openDirectory(DirectoryImport source) {
        try {
            return directories.open(source.library(), source.sourceId(), source.revision(), source.relativePath());
        } catch (IOException | IllegalArgumentException e) {
            throw new Conflict("文件不可访问或来源配置已变化，请重新扫描");
        }
    }

    // 对象存储的上传已结束，这一步集中登记资料、版本和后续任务。
    private Document registerStored(KnowledgeUpload upload, DirectoryImport source, long modified) {
        libraries.requireWritable(upload.library());
        UUID id = upload.documentId();
        if (db.insert(upload, upload.objectKey()) == 0) {
            var previous = source == null ? db.registeredUpload(upload) : db.registeredDirectory(source);
            if (previous != null) return previous;
            throw new RegistrationIdConflict();
        }
        UUID activeId = upload.replacesDocumentId();
        if (activeId != null) {
            String groupValue = db.lockActive(upload.library(), activeId);
            if (groupValue == null) throw new Conflict("资料已变化，请刷新后重试");
            UUID group = UUID.fromString(groupValue);
            if (tasks.hasUnfinished(activeId) || db.hasStaged(group))
                throw new Conflict("资料正在处理或已有待切换版本，请稍后再试");
            var active = db.find(upload.library(), activeId);
            if (active == null) throw new Conflict("资料已变化，请刷新后重试");
            if (KnowledgeUpload.supportsIndex(active.fileName()) && !KnowledgeUpload.supportsIndex(upload.fileName())
                    && !upload.acceptArchiveOnly())
                throw new Conflict("新版只支持存档，确认旧版索引将清理后再替换");
            if (source != null && !db.directoryReplacementMatches(upload.library(), source.sourceId(),
                    source.revision(), source.relativePath(), activeId))
                throw new Conflict("资料与目录文件的对应关系已变化，请重新扫描");
            if (db.stage(id, group) != 1) throw new IllegalStateException("无法创建新版本");
        }
        if (source != null && db.attachDirectory(upload.library(), id, source.sourceId(), source.revision(),
                source.relativePath(), modified) != 1) throw new Conflict("来源配置已变化，请重新扫描后导入");
        var document = db.find(upload.library(), id);
        if (document == null) throw new IllegalStateException("无法读取刚登记的资料");
        libraries.recordNewVersion(upload.library());
        if (document.fileName().toLowerCase(java.util.Locale.ROOT).endsWith(".xmind"))
            enqueue(id, "parse", upload.userId(), "{}");
        if (activeId != null && versions.activateIfReady(upload.library(), id)) return db.find(upload.library(), id);
        return document;
    }

    @Transactional
    // 用户重试进入现有状态和任务协调流程，避免重复写已在执行的索引。
    public void retry(String library, UUID id, Retry part, String user) {
        if (id == null || part == null || library == null || library.isBlank())
            throw new IllegalArgumentException("缺少资料或重试类型");
        requireUser(user);
        libraries.requireWritable(library);
        if (db.lockDocument(library, id) == null) throw new IllegalArgumentException("资料不存在");
        if (tasks.hasUnfinished(id)) throw new Conflict("资料正在处理或结果待确认，请稍后再试");
        int changed = switch (part) {
            case PARSE -> db.retryParse(library, id);
            case RELATION -> db.retryIndex(library, id, true);
            case DOCUMENT -> db.retryIndex(library, id, false);
        };
        if (changed != 1) throw new IllegalArgumentException("资料当前状态不支持重试");
        switch (part) {
            case PARSE -> enqueue(id, "parse", user, "{}");
            case RELATION -> enqueue(id, "relation_index", user, "{}");
            case DOCUMENT -> enqueue(id, "document_index", user, "{\"pageTaskScoped\":true}");
        }
    }

    private void enqueue(UUID id, String kind, String user, String detail) {
        if (tasks.enqueue(id, kind, user, detail) != 1) throw new IllegalStateException("无法登记资料处理任务");
    }

    private void requireLibrary(String library) {
        if (library == null || library.isBlank() || !db.libraryExists(library))
            throw new IllegalArgumentException("知识库不存在");
    }

    private void validateUpload(KnowledgeUpload upload) {
        if (upload == null || upload.library() == null || upload.library().isBlank() || upload.documentId() == null
                || upload.documentId().equals(upload.replacesDocumentId()) || upload.sizeBytes() <= 0
                || !KnowledgeUpload.fileName(upload.fileName()).equals(upload.fileName()))
            throw new IllegalArgumentException("资料登记信息无效");
        requireUser(upload.userId());
    }

    private void requireUser(String user) {
        if (user == null || user.isBlank() || user.length() > 128) throw new IllegalArgumentException("缺少操作者");
    }
}
