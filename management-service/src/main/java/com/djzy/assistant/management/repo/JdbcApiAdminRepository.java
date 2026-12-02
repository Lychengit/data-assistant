package com.djzy.assistant.management.repo;

import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

public final class JdbcApiAdminRepository implements ApiAdminRepository {
    private final JdbcTemplate jdbc;

    public JdbcApiAdminRepository(DataSource dataSource) {
        this(new JdbcTemplate(dataSource));
    }

    public JdbcApiAdminRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<EndpointStatus> list() {
        return jdbc.query("SELECT endpoint_code, service, enabled FROM sys_api WHERE endpoint_code IS NOT NULL ORDER BY endpoint_code",
                (rs, row) -> new EndpointStatus(rs.getString("endpoint_code"), rs.getString("service"), rs.getBoolean("enabled")));
    }

    @Override
    public Optional<EndpointStatus> lockByCode(String endpointCode) {
        return jdbc.query("SELECT endpoint_code, service, enabled FROM sys_api WHERE endpoint_code = ? FOR UPDATE",
                (rs, row) -> new EndpointStatus(rs.getString("endpoint_code"), rs.getString("service"), rs.getBoolean("enabled")), endpointCode)
                .stream().findFirst();
    }

    @Override
    public boolean setEnabled(String endpointCode, boolean enabled) {
        return jdbc.update("UPDATE sys_api SET enabled = ?, updated_at = now() WHERE endpoint_code = ?", enabled, endpointCode) == 1;
    }
}
