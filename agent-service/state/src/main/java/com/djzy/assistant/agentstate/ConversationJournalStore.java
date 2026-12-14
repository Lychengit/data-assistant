package com.djzy.assistant.agentstate;

import io.agentscope.core.journal.ThreadJournalStore;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.store.JdbcStore;
import io.agentscope.harness.agent.filesystem.remote.RemoteFilesystem;
import io.agentscope.harness.agent.journal.WorkspaceThreadJournalStore;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/** 原生 EVENT_LOG 独占存储命名空间，模型的工作区工具无法访问原始日志。 */
public final class ConversationJournalStore {
    private ConversationJournalStore() {}

    public static ThreadJournalStore create(DataSource dataSource) {
        // 直接使用支持原子更新的原生 JdbcStore，避免退回本机 SQLite 或普通文件系统。
        var dialect = AbstractJdbcDialect.from(dataSource).autoCreateTable(false).build();
        var store = JdbcStore.builder(dataSource).dialect(dialect).build();
        var files = new RemoteFilesystem(store,
                ctx -> List.of("conversation-journal", Objects.requireNonNull(ctx.getUserId())));
        return new WorkspaceThreadJournalStore(files);
    }
}
