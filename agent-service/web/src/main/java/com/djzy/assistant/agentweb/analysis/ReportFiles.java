package com.djzy.assistant.agentweb.analysis;

import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks;
import com.djzy.assistant.agentweb.tool.ToolPlane;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 普通聊天与定时任务共用正式附件登记、归属和下载检查。 */
@Component
public final class ReportFiles {
    private static final Logger LOG = LoggerFactory.getLogger(ReportFiles.class);
    private final SqlMapper sql;
    private final ObjectStorage storage;
    private final TransactionTemplate transaction;
    private final ObjectProvider<ScheduledTasks> tasks;
    private final AtomicBoolean recovering = new AtomicBoolean();

    public ReportFiles(DataSource db, ObjectStorage storage, TransactionTemplate transaction,
                       ObjectProvider<ScheduledTasks> tasks) {
        sql = new SqlMapper(db, ReportFiles.class);
        this.storage = storage;
        this.transaction = transaction;
        this.tasks = tasks;
    }

    @FunctionalInterface
    public interface Check { void verify() throws Exception; }

    /** 路径只由平台内部提供；脚本无法直接指定宿主路径。 */
    public record Attachment(String name, Path file) {}
    public record SavedAttachment(String id, String name) {}
    @FunctionalInterface
    private interface Open { InputStream open() throws Exception; }
    private record Upload(String name, long size, Path file, Open open) {}
    private record Staged(String id, String key, String name, long size, String marker) {}

    public String save(ToolInvocationRequest request, long owner, Run run, String name, byte[] content,
                       Map<String, String> sources, Check check) throws Exception {
        return saveUploads(request, owner, run, List.of(new Upload(name, content.length, null,
                () -> new java.io.ByteArrayInputStream(content))), sources, check).getFirst().id();
    }

    public String save(ToolInvocationRequest request, long owner, Run run, String name, Path content,
                       Map<String, String> sources, Check check) throws Exception {
        return saveBatch(request, owner, run, List.of(new Attachment(name, content)), sources, check).getFirst().id();
    }

    public List<SavedAttachment> saveBatch(ToolInvocationRequest request, long owner, Run run,
                                           List<Attachment> attachments, Map<String, String> sources,
                                           Check check) throws Exception {
        if (attachments.isEmpty()) throw new IllegalArgumentException("附件列表不能为空");
        var uploads = new ArrayList<Upload>();
        for (var attachment : attachments) {
            Path file = attachment.file();
            uploads.add(new Upload(attachment.name(), Files.size(file), file, null));
        }
        return saveUploads(request, owner, run, uploads, sources, check);
    }

    private List<SavedAttachment> saveUploads(ToolInvocationRequest request, long owner, Run run,
                                               List<Upload> uploads, Map<String, String> sources, Check check)
            throws Exception {
        if (sources.isEmpty() && run == null) throw new SecurityException();
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("附件上传不能在外层事务内执行");
        var scheduled = run == null ? null : tasks.getObject();
        String versions = sources.isEmpty() ? null : AnalysisData.JSON.writeValueAsString(sources);
        var staged = new ArrayList<Staged>();
        Long batch = transaction.execute(status -> {
            Long id = sql.one("reserveBatch", Map.of());
            if (id == null) throw new IllegalStateException("附件批次创建失败");
            for (var upload : uploads) {
                String artifact = UUID.randomUUID().toString();
                var file = new Staged(artifact, "reports/batch-" + id + "-" + artifact, upload.name(),
                        upload.size(), UUID.randomUUID().toString());
                staged.add(file);
                if (sql.write("reserveItem", Map.of("batch", id, "id", file.id(), "key", file.key(),
                        "marker", file.marker())) != 1) {
                    status.setRollbackOnly();
                    return null;
                }
            }
            return id;
        });
        if (batch == null) throw new IllegalStateException("附件批次创建失败");
        try {
            for (int i = 0; i < uploads.size(); i++) {
                var upload = uploads.get(i);
                var file = staged.get(i);
                if (i > 0) check.verify();
                boolean started = Boolean.TRUE.equals(transaction.execute(status -> {
                    if (sql.write("lockActiveBatch", Map.of("batch", batch)) != 1) return false;
                    return sql.write("beginItem", Map.of("batch", batch, "id", file.id())) == 1;
                }));
                if (!started) throw new SecurityException();
                boolean created;
                if (upload.file() != null) {
                    created = storage.putOwnedFileIfAbsent(file.key(), upload.file(), upload.size(), file.marker(), uploadId -> {
                        if (uploadId == null || uploadId.isBlank() || uploadId.length() > 2048)
                            throw new IllegalStateException("分片上传编号无效");
                        boolean recorded = Boolean.TRUE.equals(transaction.execute(status -> {
                            if (sql.write("lockActiveBatch", Map.of("batch", batch)) != 1) return false;
                            return sql.write("recordMultipart", Map.of("batch", batch, "id", file.id(),
                                    "upload", uploadId)) == 1;
                        }));
                        if (!recorded) throw new SecurityException();
                    });
                } else {
                    try (var in = upload.open().open()) {
                        created = storage.putOwnedStreamIfAbsent(file.key(), in, upload.size(), file.marker());
                    }
                }
                int marked = sql.write("finishItem", Map.of("batch", batch, "id", file.id(),
                        "state", created ? "confirmed" : "conflict"));
                if (marked != 1) throw new IllegalStateException("附件状态无法确认");
                if (!created) throw new IllegalStateException("附件编号冲突");
            }
            check.verify();
            // 短事务锁定批次，再锁定期次并登记全部附件。上传与权限检查在事务外。
            boolean saved = Boolean.TRUE.equals(transaction.execute(status -> {
                if (sql.write("lockActiveBatch", Map.of("batch", batch)) != 1) return false;
                if (scheduled != null && !scheduled.attach(run, request.sessionId(), request.turnId())) return false;
                if (!Boolean.TRUE.equals(sql.one("itemsConfirmed", Map.of("batch", batch)))) return false;
                for (var file : staged) {
                    int count = sql.write("register", SqlMapper.params("id", file.id(), "key", file.key(),
                            "name", file.name(), "size", file.size(), "login", request.userId(),
                            "session", request.sessionId(), "turn", request.turnId(), "owner", owner,
                            "run", run == null ? null : run.id(), "versions", versions, "analysis", versions != null,
                            "batch", batch));
                    if (count != 1) {
                        status.setRollbackOnly();
                        return false;
                    }
                }
                if (sql.write("publishBatch", Map.of("batch", batch)) != 1) {
                    status.setRollbackOnly();
                    return false;
                }
                sql.write("forgetItems", Map.of("batch", batch));
                return true;
            }));
            if (!saved) throw new SecurityException();
            return staged.stream().map(file -> new SavedAttachment(file.id(), file.name())).toList();
        } catch (Exception failure) {
            try {
                // 提交结果未知时先查共享状态：已发布的批次不会进入清理。
                sql.write("markCleaning", Map.of("batch", batch, "done", true));
                recoverUploads();
            } catch (Exception cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private void cleanBatch(long batch, String claim) {
        Map<String, Object> params = Map.of("batch", batch, "claim", claim, "failed", false);
        for (var item : sql.<SqlRow>list("confirmedItems", params)) {
            storage.delete(item.getString("key"));
            sql.write("markCleaned", Map.of("batch", batch, "claim", claim, "id", item.getString("id")));
        }
        var uncertain = sql.<SqlRow>list("uncertainItems", params);
        for (var item : uncertain) {
            // 只清理标记与本次上传匹配的对象；仍保留记录，以捕获可能迟到的写入。
            String uploadId = item.getString("upload");
            if (uploadId != null) storage.abortUnfinishedUpload(item.getString("key"), uploadId);
            var ownership = storage.ownership(item.getString("key"), item.getString("marker"));
            if (ownership == ObjectStorage.Ownership.OWNED)
                storage.delete(item.getString("key"));
        }
        if (!uncertain.isEmpty())
            LOG.warn("附件上传状态不明，持续核查 batch={} count={}", batch, uncertain.size());
        sql.write("forgetCleanBatch", params);
        sql.write("deferRecovery", params);
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 60000)
    public void recoverUploads() {
        if (!recovering.compareAndSet(false, true)) return;
        Thread.startVirtualThread(() -> {
            try {
                sql.write("fenceExpired", Map.of());
                for (int i = 0; i < 100; i++) {
                    String claim = UUID.randomUUID().toString();
                    var claimed = sql.<Long>list("claimCleaning", Map.of("claim", claim));
                    if (claimed.isEmpty()) break;
                    if (claimed.size() != 1) throw new IllegalStateException("回收批次领取结果无效");
                    long batch = claimed.getFirst();
                    try {
                        cleanBatch(batch, claim);
                    } catch (RuntimeException e) {
                        LOG.warn("附件回收未完成，将再次尝试", e);
                        try { sql.write("deferRecovery", Map.of("batch", batch, "claim", claim, "failed", true)); }
                        catch (RuntimeException ignored) {}
                    }
                }
                storage.cleanupAbandonedUploads();
                sql.write("forgetPublishedBatches", Map.of());
            } catch (RuntimeException e) {
                LOG.warn("附件回收巡检未完成", e);
            } finally {
                recovering.set(false);
            }
        });
    }

    public record StreamDownload(String filename, Long size, InputStream stream) {}

    public StreamDownload downloadStream(String login, String token, String id, ToolPlane tools) {
        var file = authorizedFile(login, token, id, tools);
        try {
            var stream = storage.openStream(file.getString("locator")).orElseThrow(ApiException::notFound);
            Object size = file.get("size_bytes");
            return new StreamDownload(file.getString("name"), size instanceof Number n ? n.longValue() : null, stream);
        } catch (ObjectStorage.UnavailableException e) {
            throw ApiException.unavailable();
        }
    }

    private SqlRow authorizedFile(String login, String token, String id, ToolPlane tools) {
        var rows = sql.<SqlRow>list("download", Map.of("login", login, "id", id));
        if (rows.size() != 1) throw ApiException.notFound();
        var file = rows.getFirst();
        String versions = file.getString("versions");
        if (versions != null) {
            try {
                tools.verifyAnalysisSources(token, AnalysisService.sources(versions));
            } catch (Exception denied) {
                throw ApiException.notFound();
            }
        }
        return file;
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 3600000)
    public void expire() {
        for (String key : sql.<String>list("expired", Map.of())) {
            storage.delete(key);
            sql.write("forget", Map.of("key", key));
        }
    }
}
