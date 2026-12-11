package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.util.List;
import javax.sql.DataSource;

/**
 * {@link RoleAdminRepository} 的 PG 实现。
 *
 * <p>只读、零缓存（§0.3-4）：新建的角色下一轮问就出现，不用重启管理端。
 */
public final class JdbcRoleAdminRepository implements RoleAdminRepository {

    private final SqlMapper sqlMapper;

    public JdbcRoleAdminRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcRoleAdminRepository.class);
    }

    @Override
    public List<RoleView> listAll() {
        return sqlMapper.rows("list", params(), rs ->
                        new RoleView(rs.getString("role_code"), rs.getString("role_name"), rs.getString("remark")));
    }
}
