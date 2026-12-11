package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import javax.sql.DataSource;

/**
 * {@link ConfigAuditWriter} 的 PG 实现（§20.7）：与合规审计同样**同步直写、一条不漏**。
 *
 * <p>{@code before} / {@code after} 是 {@code jsonb} 列，PG 需要显式 cast；
 * 异构库（如测试用 H2）可传入等列序的纯文本 INSERT 语句。
 */
public final class JdbcConfigAuditWriter implements ConfigAuditWriter {

    /** PostgreSQL 方言（默认）。 */

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SqlMapper sqlMapper;
    private final boolean postgres;

    public JdbcConfigAuditWriter(DataSource dataSource) {
        this(dataSource, true);
    }

    public JdbcConfigAuditWriter(DataSource dataSource, boolean postgres) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcConfigAuditWriter.class);
        this.postgres = postgres;
    }

    @Override
    public void write(ConfigAuditEntry entry) {
        sqlMapper.write("insertAudit", params(
                "postgres", postgres,
                "who", entry.who(),
                "target", entry.target(),
                "field", entry.field(),
                "before", json(entry.before()),
                "after", json(entry.after()),
                "requestId", entry.requestId(),
                "createdAt", Timestamp.from(entry.createdAt())));
    }

    private static String json(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return MAPPER.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("配置审计 JSON 序列化失败", e);
        }
    }
}
