package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.permission.PermissionAuditEntry;
import com.djzy.assistant.common.permission.PermissionAuditWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import javax.sql.DataSource;

/**
 * {@link PermissionAuditWriter} 的 PG 实现：**同步直写、一条不漏**（§0.3-3 / §20.4），
 * 失败即抛错告警——不参与「日志先行 + 异步落库」的取舍。
 *
 * <p>{@code role_ids} / {@code scope_snapshot} 是 {@code jsonb} 列，PG 需要显式 cast；
 * 异构库（如测试用 H2）可传入等列序的纯文本 INSERT 语句。
 */
public final class JdbcPermissionAuditWriter implements PermissionAuditWriter {

    /** PostgreSQL 方言（默认）。 */

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SqlMapper sqlMapper;
    private final boolean postgres;

    public JdbcPermissionAuditWriter(DataSource dataSource) {
        this(dataSource, true);
    }

    public JdbcPermissionAuditWriter(DataSource dataSource, boolean postgres) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcPermissionAuditWriter.class);
        this.postgres = postgres;
    }

    @Override
    public void write(PermissionAuditEntry entry) {
        sqlMapper.write("insertAudit", params(
                "postgres", postgres,
                "traceId", entry.traceId(),
                "requestId", entry.requestId(),
                "userId", entry.userId(),
                "roleIds", json(entry.roleIds()),
                "toolName", entry.toolName(),
                "decision", entry.decision() == null ? null : entry.decision().name(),
                "reason", entry.reason(),
                "scopeSnapshot", json(entry.scopeSnapshot()),
                "createdAt", Timestamp.from(entry.createdAt())));
    }

    private static String json(Object value) {
        try {
            return MAPPER.writeValueAsString(value == null ? null : value);
        } catch (Exception e) {
            return null;
        }
    }
}
