package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * {@link RoleApiAdminRepository} 的 PG 实现。
 *
 * <p>{@code role_api} 现在是**纯关联表**（{@code role_id, api_id}）：授权只说"能不能调"，
 * 不说"能看多大范围"——范围由接口服务基于登录人推导（§19.1）。
 */
public final class JdbcRoleApiAdminRepository implements RoleApiAdminRepository {

    private final SqlMapper sqlMapper;

    public JdbcRoleApiAdminRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcRoleApiAdminRepository.class);
    }

    @Override
    public List<RoleApiGrantView> listByRole(String roleCode) {
        return sqlMapper.rows("list", params("roleCode", roleCode), rs -> view(rs));
    }

    @Override
    public Optional<RoleApiGrantView> find(String roleCode, String endpointCode) {
        return sqlMapper.rows("find", params("roleCode", roleCode, "endpointCode", endpointCode), rs -> view(rs)).stream().findFirst();
    }

    @Override
    public void grant(String roleCode, String endpointCode) {
        long roleId = requireId("roleId", roleCode, "角色不存在：" + roleCode);
        long apiId = requireId("apiId", endpointCode, "接口未注册：" + endpointCode);
        Long granted = sqlMapper.<Long>one("exists", params("roleId", roleId, "apiId", apiId));
        if (granted != null && granted > 0) {
            return;
        }
        sqlMapper.write("insert", params("roleId", roleId, "apiId", apiId));
    }

    @Override
    public boolean delete(String roleCode, String endpointCode) {
        Optional<Long> roleId = findId("roleId", roleCode);
        if (roleId.isEmpty()) {
            return false;
        }
        Optional<Long> apiId = findId("apiId", endpointCode);
        return apiId.isPresent() && sqlMapper.write("delete", params("roleId", roleId.get(), "apiId", apiId.get())) > 0;
    }

    private static RoleApiGrantView view(SqlRow rs) {
        return new RoleApiGrantView(
                rs.getString("role_code"), rs.getString("endpoint_code"), rs.getString("http_method"), rs.getString("http_path"),
                rs.getBoolean("enabled"));
    }

    private long requireId(String statement, String code, String message) {
        return findId(statement, code).orElseThrow(() -> new IllegalArgumentException(message));
    }

    private Optional<Long> findId(String statement, String code) {
        return sqlMapper.<Long>list(statement, params("code", code)).stream().findFirst();
    }
}
