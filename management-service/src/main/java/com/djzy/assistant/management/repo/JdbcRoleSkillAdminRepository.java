package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/**
 * {@link RoleSkillAdminRepository} 的 PG 实现。
 *
 * <p>{@code role_skill} 是三列关联表（{@code role_id, skill_id, can_view}）：
 * 与 {@code role_api} 不同，它多一个「可见性」开关——不可见的技能不进网关下发的能力集，
 * 也就不会出现在模型的工作区里（§4.7）。
 */
public final class JdbcRoleSkillAdminRepository implements RoleSkillAdminRepository {

    private final SqlMapper sqlMapper;

    public JdbcRoleSkillAdminRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcRoleSkillAdminRepository.class);
    }

    @Override
    public List<RoleSkillGrantView> listByRole(String roleCode) {
        return sqlMapper.rows("list", params("roleCode", roleCode), rs -> view(rs));
    }

    @Override
    public Optional<RoleSkillGrantView> find(String roleCode, String skillCode) {
        return sqlMapper.rows("find", params("roleCode", roleCode, "skillCode", skillCode), rs -> view(rs)).stream().findFirst();
    }

    @Override
    public void grant(String roleCode, String skillCode, boolean canView) {
        long roleId = requireId("roleId", roleCode, "角色不存在：" + roleCode);
        long skillId = requireId("grantableSkillId", skillCode, "技能不存在或已归档：" + skillCode);
        if (sqlMapper.write("update", params("canView", canView, "roleId", roleId, "skillId", skillId)) == 0) {
            sqlMapper.write("insert", params("roleId", roleId, "skillId", skillId, "canView", canView));
        }
    }

    @Override
    public boolean revoke(String roleCode, String skillCode) {
        Optional<Long> roleId = findId("roleId", roleCode);
        Optional<Long> skillId = findId("skillId", skillCode);
        if (roleId.isEmpty() || skillId.isEmpty()) {
            return false;
        }
        return sqlMapper.write("delete", params("roleId", roleId.get(), "skillId", skillId.get())) > 0;
    }

    private static RoleSkillGrantView view(SqlRow rs) {
        return new RoleSkillGrantView(
                rs.getString("role_code"),
                rs.getLong("skill_id"),
                rs.getString("skill_code"),
                rs.getString("skill_name"),
                rs.getBoolean("can_view"));
    }

    private long requireId(String statement, String code, String message) {
        return findId(statement, code).orElseThrow(() -> new IllegalArgumentException(message));
    }

    private Optional<Long> findId(String statement, String code) {
        return sqlMapper.<Long>list(statement, params("code", code)).stream().findFirst();
    }
}
