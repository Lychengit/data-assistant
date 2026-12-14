package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.permission.PermissionRepository;
import java.util.List;
import javax.sql.DataSource;

/**
 * {@link PermissionRepository} 的 PG 实现（零缓存直查，§0.3-4）。
 *
 * <p>只取数、不判定：并集公式与 fail-closed 语义仍由 {@code AuthorizationService} 唯一实现（§4.9）。
 *
 * <p>口径：{@code userId} = {@code sys_user.username}（与 {@code permission_audit.user_id VARCHAR(64)} 一致，
 * 也让审计日志里出现的是可读的用户标识）；{@code roleId} = {@code sys_role.role_code}；
 * 接口一律用 {@code sys_api.id} 表示（授权比对的键，见 {@link PermissionRepository} 的说明）。
 */
public final class JdbcPermissionRepository implements PermissionRepository {

    private final SqlMapper sqlMapper;

    public JdbcPermissionRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcPermissionRepository.class);
    }

    @Override
    public List<String> roleIdsOf(String userId) {
        if (isBlank(userId)) {
            return List.of();
        }
        return sqlMapper.<String>list("rolesOfUser", params("userId", userId));
    }

    @Override
    public List<String> featureCodesOfUser(String userId) {
        return isBlank(userId) ? List.of() : sqlMapper.list("userFeatures", params("userId", userId));
    }

    @Override
    public List<String> skillCodesOfRoles(List<String> roleIds) {
        if (isEmpty(roleIds)) {
            return List.of();
        }
        return sqlMapper.list("skillsOfRoles", params("roleIds", roleIds));
    }

    @Override
    public List<Long> approvedApiIdsOfSkill(String skillCode) {
        if (isBlank(skillCode)) {
            return List.of();
        }
        return sqlMapper.<Long>list("approvedApisOfSkill", params("skillCode", skillCode));
    }

    @Override
    public List<Long> directApiIdsOfRoles(List<String> roleIds) {
        if (isEmpty(roleIds)) {
            return List.of();
        }
        return sqlMapper.list("directApisOfRoles", params("roleIds", roleIds));
    }

    private static boolean isEmpty(List<String> values) {
        return values == null || values.isEmpty();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
