package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.audit.AuditReadEntry;
import com.djzy.assistant.common.audit.AuditReadWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import javax.sql.DataSource;

/**
 * {@link AuditReadWriter} 的 PG 实现（{@code audit_read_audit}，§20.4）。
 *
 * <p>写在**读之前**：先落「谁要查审计」，再查审计内容。这样即便查询超时/崩溃，
 * 也能留下「有人尝试翻看审计」的痕迹。
 */
public final class JdbcAuditReadWriter implements AuditReadWriter {

    /** PostgreSQL 方言（默认）：{@code params} 是 {@code jsonb}，需要显式 cast。 */

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SqlMapper sqlMapper;
    private final boolean postgres;

    public JdbcAuditReadWriter(DataSource dataSource) {
        this(dataSource, true);
    }

    public JdbcAuditReadWriter(DataSource dataSource, boolean postgres) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcAuditReadWriter.class);
        this.postgres = postgres;
    }

    @Override
    public void write(AuditReadEntry entry) {
        sqlMapper.write("insertAudit", params(
                "postgres", postgres,
                "who", entry.who(),
                "action", entry.action(),
                "params", json(entry.params()),
                "outcome", entry.outcome().name(),
                "rowCount", entry.rowCount(),
                "reason", entry.reason(),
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
