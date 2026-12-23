package com.djzy.assistant.agentweb.analysis;

import com.djzy.assistant.agentweb.scheduled.ScheduledTaskMapper.Run;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks;
import com.djzy.assistant.agentweb.tool.ToolPlane;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/** 普通聊天与定时任务共用正式附件登记、归属和下载检查。 */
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

    public String save(ToolInvocationRequest request, long owner, Run run, String name, byte[] content,
                       Map<String, String> sources, Check check) throws Exception {
        if (sources.isEmpty() && run == null) throw new SecurityException();
        var scheduled = run == null ? null : tasks.getObject();
        if (scheduled != null && scheduled.hasCurrentReport(run)) throw new SecurityException();
        String id = UUID.randomUUID().toString();
        String key = "reports/" + id;
        String versions = sources.isEmpty() ? null : AnalysisData.JSON.writeValueAsString(sources);
        if (!storage.putIfAbsent(key, content)) throw new IllegalStateException("附件编号冲突");
        try {
            check.verify();
        } catch (Exception denied) {
            storage.delete(key);
            throw denied;
        }
        // 对象 I/O 和网关校验均在事务外。期次绑定与登记原子提交，提交结果未知时不删除可能已发布的对象。
        boolean saved = Boolean.TRUE.equals(transaction.execute(status -> {
            if (scheduled != null && !scheduled.attach(run, request.sessionId(), request.turnId(), id, name)) return false;
            int count = sql.write("register", SqlMapper.params("id", id, "key", key, "name", name, "size", content.length,
                    "login", request.userId(), "session", request.sessionId(), "turn", request.turnId(), "owner", owner,
                    "run", run == null ? null : run.id(), "versions", versions, "analysis", versions != null));
            if (count != 1) status.setRollbackOnly();
            return count == 1;
        }));
        if (!saved) {
            storage.delete(key);
            throw new SecurityException();
        }
        return id;
    }

    public record Download(String filename, byte[] bytes) {}

    public Download download(String login, String token, String id, ToolPlane tools) {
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
        try {
            return new Download(file.getString("name"), storage.get(file.getString("locator")).orElseThrow(ApiException::notFound));
        } catch (ObjectStorage.UnavailableException e) { throw ApiException.unavailable(); }
    }

    @Scheduled(initialDelay = 60000, fixedDelay = 3600000)
    public void expire() {
        for (String key : sql.<String>list("expired", Map.of())) {
            storage.delete(key);
            sql.write("forget", Map.of("key", key));
        }
    }
}
