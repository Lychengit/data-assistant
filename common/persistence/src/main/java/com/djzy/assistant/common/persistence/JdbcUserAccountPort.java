package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.djzy.assistant.common.identity.UserAccount;
import com.djzy.assistant.common.identity.UserAccountPort;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** {@link UserAccountPort} 的 PG 实现（{@code sys_user}，§4.2）。 */
public final class JdbcUserAccountPort implements UserAccountPort {

    /** 口径：{@code userId} = {@code sys_user.username}（与权限库、用户状态查询一致，§4.9）。 */
    private final SqlMapper sqlMapper;

    public JdbcUserAccountPort(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcUserAccountPort.class);
    }

    @Override
    public Optional<UserAccount> findByUsername(String username) {
        if (username == null || username.isBlank()) {
            return Optional.empty();
        }
        return first(sqlMapper.rows("find", params("username", username), JdbcUserAccountPort::mapRow));
    }

    @Override
    public Optional<UserAccount> findById(String userId) {
        return findByUsername(userId);
    }

    private static UserAccount mapRow(SqlRow rs) {
        String username = rs.getString("username");
        return new UserAccount(
                username,
                username,
                rs.getString("password_hash"),
                rs.getString("display_name"),
                "active".equalsIgnoreCase(rs.getString("status")));
    }

    private static Optional<UserAccount> first(List<UserAccount> rows) {
        return rows.stream().findFirst();
    }
}
