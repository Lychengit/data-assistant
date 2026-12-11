package com.djzy.assistant.iface.doctor.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.sql.Timestamp;
import java.time.Instant;
import javax.sql.DataSource;

/**
 * {@link ArtifactRegistry} 的 PG 实现。
 *
 * <p>一列一个占位符，没有任何字符串拼装的机会（§4.3 L2）——这份数据里 {@code name} 是用户可控的。
 */
public final class JdbcArtifactRegistry implements ArtifactRegistry {

    private final SqlMapper sqlMapper;

    public JdbcArtifactRegistry(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcArtifactRegistry.class);
    }

    @Override
    public void register(
            String artifactId,
            String sessionId,
            String name,
            long sizeBytes,
            String locator,
            Instant expiresAt) {
        sqlMapper.write("registerArtifact", params(
                        "artifactId", artifactId,
                        "sessionId", sessionId,
                        "name", name,
                        "sizeBytes", sizeBytes,
                        "locator", locator,
                        "expiresAt", expiresAt == null ? null : Timestamp.from(expiresAt)));
    }
}