package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.identity.UserStatusPort;
import java.util.List;
import javax.sql.DataSource;

/**
 * {@link UserStatusPort} 的 PG 实现（{@code sys_user.status}）：网关每次请求查一次，
 * 停用 / 离职立即失效（§19.4）。查不到按停用处理（fail-closed）。
 */
public final class JdbcUserStatusPort implements UserStatusPort {

    private final SqlMapper sqlMapper;

    public JdbcUserStatusPort(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcUserStatusPort.class);
    }

    @Override
    public boolean isActive(String userId) {
        if (userId == null || userId.isBlank()) {
            return false;
        }
        List<String> status = sqlMapper.<String>list("statusOfUser", params("userId", userId));
        return status.stream().findFirst().map(s -> "active".equalsIgnoreCase(s)).orElse(false);
    }
}
