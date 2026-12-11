package com.djzy.assistant.knowledge;

import java.util.UUID;
import java.time.Instant;
import java.util.Map;
import javax.sql.DataSource;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.persistence.JdbcConfigAuditWriter;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeLibraryLifecycle {
    private final KnowledgeLibraryMapper libraries;
    private final KnowledgeDeletion deletion;
    private final JdbcConfigAuditWriter audit;

    KnowledgeLibraryLifecycle(KnowledgeLibraryMapper libraries, KnowledgeDeletion deletion, DataSource source) {
        this.libraries = libraries;
        this.deletion = deletion;
        this.audit = new JdbcConfigAuditWriter(source);
    }

    @Transactional
    public void requestDeletion(String library, long revision, String user) {
        if (library == null || user == null || user.isBlank() || user.length() > 128)
            throw new IllegalArgumentException("缺少知识库或操作者");
        var state = libraries.lock(library);
        if (state == null) throw new IllegalArgumentException("知识库不存在");
        if ("deleting".equals(state) || "deleted".equals(state)) return;
        if (libraries.requestDeletion(library, revision, user) != 1)
            throw new KnowledgeDocuments.Conflict("知识库配置已变化，请刷新后重新确认");
        // 重试失败的资料组时沿用原任务的分段完成标记。
        if ("delete_failed".equals(state)) {
            var candidate = libraries.readyDocument(library);
            if (candidate != null) deletion.submit(library, UUID.fromString(candidate), false, user);
        }
        audit.write(new ConfigAuditEntry(user, "knowledge", library, Map.of("lifecycle", state),
                Map.of("lifecycle", "deleting"), UUID.randomUUID().toString(), Instant.now()));
    }

    @Transactional
    public void advance() {
        var pending = libraries.next();
        if (pending == null) return;
        String code = pending.code();
        libraries.cancelWaitingIndexes(code);
        if (!libraries.hasDocuments(code)) {
            // 保留库和资料标识，历史引用可明确返回已不可用。
            libraries.removeRoles(code);
            libraries.disableDirectories(code);
            libraries.markDeleted(code);
            return;
        }
        if (libraries.hasFailedDeletion(code)) {
            libraries.markFailed(code);
            return;
        }
        var document = libraries.readyDocument(code);
        if (document != null) deletion.submit(code, UUID.fromString(document), false, pending.user());
        // 等待外部结果的知识库排到队尾，让其他库也能推进。
        libraries.defer(code);
    }

    void requireWritable(String library) {
        if (!"active".equals(libraries.lock(library)))
            throw new KnowledgeDocuments.Conflict("知识库已归档、正在删除或不存在");
    }

    void recordNewVersion(String library) {
        libraries.recordNewVersion(library);
    }
}
