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
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 普通聊天与定时任务共用附件登记和归属检查。 */
@Component
public final class ReportFiles {
    private final SqlMapper sql;
    private final ObjectStorage storage;
    private final TransactionTemplate transaction;
    private final ObjectProvider<ScheduledTasks> tasks;

    public ReportFiles(DataSource db, ObjectStorage storage, TransactionTemplate transaction,
                       ObjectProvider<ScheduledTasks> tasks) {
        sql = new SqlMapper(db, ReportFiles.class);
        this.storage = storage;
        this.transaction = transaction;
        this.tasks = tasks;
    }

    @FunctionalInterface
    public interface Check { void verify() throws Exception; }
    public record Attachment(String name, Path file) {}
    public record SavedAttachment(String id, String name) {}
    public record FileFailure(String name, String status, String message) {}
    public record Delivery(List<SavedAttachment> saved, List<FileFailure> failed) {}
    @FunctionalInterface
    private interface Open { InputStream open() throws Exception; }
    private record Upload(String name, long size, Path file, Open open) {}

    public String save(ToolInvocationRequest request, long owner, Run run, String name, byte[] content,
                       Map<String, String> sources, Check check) throws Exception {
        return saveOne(request, owner, run, new Upload(name, content.length, null,
                () -> new java.io.ByteArrayInputStream(content)), sources, check).id();
    }

    public String save(ToolInvocationRequest request, long owner, Run run, String name, Path content,
                       Map<String, String> sources, Check check) throws Exception {
        return saveOne(request, owner, run, new Upload(name, Files.size(content), content, null), sources, check).id();
    }

    public Delivery saveBatch(ToolInvocationRequest request, long owner, Run run,
                              List<Attachment> attachments, Map<String, String> sources, Check check) {
        if (attachments.isEmpty()) throw new IllegalArgumentException("附件列表不能为空");
        var saved = new ArrayList<SavedAttachment>();
        var failed = new ArrayList<FileFailure>();
        boolean stop = false;
        for (var attachment : attachments) {
            if (stop) {
                failed.add(new FileFailure(attachment.name(), "not_processed", "本轮已停止，未处理此文件"));
                continue;
            }
            try {
                check.verify();
            } catch (Exception e) {
                failed.add(new FileFailure(attachment.name(), "not_processed", "执行条件已失效或检查失败"));
                stop = true;
                continue;
            }
            try {
                var upload = new Upload(attachment.name(), Files.size(attachment.file()), attachment.file(), null);
                saved.add(saveOne(request, owner, run, upload, sources, check));
            } catch (SecurityException e) {
                failed.add(new FileFailure(attachment.name(), "not_delivered", "执行资格已失效，未确认交付"));
                stop = true;
            } catch (Exception e) {
                // 外部存储或提交的响应可能丢失；不猜测文件是否已保存。
                failed.add(new FileFailure(attachment.name(), "unknown", "文件交付未确认，可重新请求此文件"));
            }
        }
        return new Delivery(List.copyOf(saved), List.copyOf(failed));
    }

    private SavedAttachment saveOne(ToolInvocationRequest request, long owner, Run run, Upload upload,
                                    Map<String, String> sources, Check check) throws Exception {
        if (sources.isEmpty() && run == null) throw new SecurityException();
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("附件上传不能在外层事务内执行");
        check.verify();
        String id = UUID.randomUUID().toString();
        String key = "reports/" + id;
        boolean created;
        if (upload.file() != null) created = storage.putFileIfAbsent(key, upload.file(), upload.size());
        else try (var in = upload.open().open()) { created = storage.putStreamIfAbsent(key, in, upload.size()); }
        if (!created) throw new IllegalStateException("附件编号冲突");
        check.verify();
        var scheduled = run == null ? null : tasks.getObject();
        boolean registered = Boolean.TRUE.equals(transaction.execute(status -> {
            if (scheduled != null && !scheduled.attach(run, request.sessionId(), request.turnId())) return false;
            return sql.write("register", SqlMapper.params("id", id, "key", key, "name", upload.name(),
                    "size", upload.size(), "login", request.userId(), "session", request.sessionId(),
                    "turn", request.turnId(), "owner", owner, "run", run == null ? null : run.id())) == 1;
        }));
        if (!registered) throw new SecurityException();
        return new SavedAttachment(id, upload.name());
    }

    public record StreamDownload(String filename, Long size, InputStream stream) {}

    public StreamDownload downloadStream(String login, String token, String id, ToolPlane tools) {
        var rows = sql.<SqlRow>list("download", Map.of("login", login, "id", id));
        if (rows.size() != 1) throw ApiException.notFound();
        var file = rows.getFirst();
        try {
            var stream = storage.openStream(file.getString("locator")).orElseThrow(ApiException::notFound);
            Object size = file.get("size_bytes");
            return new StreamDownload(file.getString("name"), size instanceof Number n ? n.longValue() : null, stream);
        } catch (ObjectStorage.UnavailableException e) {
            throw ApiException.unavailable();
        }
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 3600000)
    public void expire() {
        for (String key : sql.<String>list("expired", Map.of())) {
            storage.delete(key);
            sql.write("forget", Map.of("key", key));
        }
    }
}
