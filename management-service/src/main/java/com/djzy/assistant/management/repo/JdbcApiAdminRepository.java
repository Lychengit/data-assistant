package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

public final class JdbcApiAdminRepository implements ApiAdminRepository {
    private final SqlMapper sqlMapper;

    public JdbcApiAdminRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcApiAdminRepository.class);
    }

    @Override
    public List<EndpointStatus> list() {
        return sqlMapper.rows("list", params(), rs -> new EndpointStatus(rs.getString("endpoint_code"), rs.getString("service"), rs.getBoolean("enabled")));
    }

    @Override
    public Optional<EndpointStatus> lockByCode(String endpointCode) {
        return sqlMapper.rows("find", params("endpointCode", endpointCode), rs -> new EndpointStatus(rs.getString("endpoint_code"), rs.getString("service"), rs.getBoolean("enabled")))
                .stream().findFirst();
    }

    @Override
    public boolean setEnabled(String endpointCode, boolean enabled) {
        return sqlMapper.write("setEnabled", params("enabled", enabled, "endpointCode", endpointCode)) == 1;
    }
}
