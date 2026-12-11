package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.audit.DataAccessAuditEntry;
import com.djzy.assistant.common.audit.DataAccessAuditWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import javax.sql.DataSource;

/**
 * {@link DataAccessAuditWriter} 的 PG 实现：**同步直写、一条不漏**（§0.3-3 / §20.4），
 * 失败即抛错由调用方告警——不参与「日志先行 + 异步落库」的取舍。
 *
 * <p>{@code scope_snapshot} 是 {@code jsonb} 列，PG 需要显式 cast；
 * 异构库（如测试用 H2）可传入等列序的纯文本 INSERT 语句。
 */
public final class JdbcDataAccessAuditWriter implements DataAccessAuditWriter {

    /** PostgreSQL 方言（默认）。 */

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SqlMapper sqlMapper;
    private final boolean postgres;

    public JdbcDataAccessAuditWriter(DataSource dataSource) {
        this(dataSource, true);
    }

    public JdbcDataAccessAuditWriter(DataSource dataSource, boolean postgres) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcDataAccessAuditWriter.class);
        this.postgres = postgres;
    }

    @Override
    public void write(DataAccessAuditEntry entry) {
        sqlMapper.write("insertAudit", params(
                "postgres", postgres,
                "requestId", entry.requestId(),
                "traceId", entry.traceId(),
                "callerKeyId", entry.callerKeyId(),
                "userId", entry.userId(),
                "service", entry.service(),
                "httpMethod", entry.httpMethod(),
                "httpPath", entry.httpPath(),
                "skillCode", entry.skillCode(),
                "scopeSnapshot", json(entry.scopeSnapshot()),
                "outcome", entry.outcome().name(),
                "reason", entry.reason(),
                "rowCount", entry.rowCount(),
                "truncated", entry.truncated(),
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