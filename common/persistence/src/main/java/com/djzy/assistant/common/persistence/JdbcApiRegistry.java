package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ApiRegistry;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** {@link ApiRegistry} 的 PG 实现（{@code sys_api}，§4.7 / §20.3）。 */
public final class JdbcApiRegistry implements ApiRegistry {

    private static final String COLUMNS = "id, name, service, http_method, http_path, kind, enabled, endpoint_code";

    private final SqlMapper sqlMapper;

    public JdbcApiRegistry(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcApiRegistry.class);
    }

    @Override
    public Optional<ApiDescriptor> findByCode(String endpointCode) {
        if (endpointCode == null || !endpointCode.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) return Optional.empty();
        return sqlMapper.rows("findByCode", params("endpointCode", endpointCode), rs -> toDescriptor(rs)).stream().findFirst();
    }

    @Override
    public List<ApiDescriptor> findByIds(Collection<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        return sqlMapper.rows("findByIds", params("ids", ids), JdbcApiRegistry::toDescriptor);
    }

    private static ApiDescriptor toDescriptor(SqlRow rs) {
        return new ApiDescriptor(
                rs.getLong("id"),
                rs.getString("name"),
                rs.getString("service"),
                rs.getString("http_method"),
                rs.getString("http_path"),
                toKind(rs.getString("kind")),
                rs.getBoolean("enabled"),
                rs.getString("endpoint_code"));
    }

    private static ApiKind toKind(String kind) {
        if ("read".equalsIgnoreCase(kind)) return ApiKind.READ;
        if ("write".equalsIgnoreCase(kind)) return ApiKind.WRITE;
        throw new IllegalStateException("接口副作用类型无效");
    }

}
