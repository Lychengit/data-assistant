package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.identity.RefreshTokenStore;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** {@link RefreshTokenStore} 的 PG 实现（{@code refresh_token}，§19.4）。 */
public final class JdbcRefreshTokenStore implements RefreshTokenStore {

    private final SqlMapper sqlMapper;

    public JdbcRefreshTokenStore(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcRefreshTokenStore.class);
    }

    @Override
    public void save(String tokenHash, String userId, Instant expiresAt, String familyHash) {
        sqlMapper.write("insert", params("tokenHash", tokenHash, "userId", userId, "expiresAt", Timestamp.from(expiresAt),
                "familyHash", familyHash));
    }

    @Override
    public Optional<Rotation> consumeForRotation(String tokenHash, Instant now) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return Optional.empty();
        }
        String family = lockFamily(tokenHash);
        if (family == null) return Optional.empty();
        Timestamp nowTs = Timestamp.from(now);
        List<String> owners = sqlMapper.rows("findUser", params("tokenHash", tokenHash, "nowTs", nowTs), rs -> rs.getString("user_id"));
        if (owners.isEmpty()) {
            return Optional.empty();
        }
        // 条件更新保证「一次性」：并发重放只能有一方把 revoked_at 从 NULL 改掉。
        int updated = sqlMapper.write("consume", params("revokedAt", nowTs, "tokenHash", tokenHash, "validAfter", nowTs));
        return updated == 1 ? Optional.of(new Rotation(owners.getFirst(), family)) : Optional.empty();
    }

    @Override
    public void revoke(String tokenHash, Instant now) {
        if (tokenHash == null || tokenHash.isBlank()) {
            return;
        }
        String family = lockFamily(tokenHash);
        if (family != null) sqlMapper.write("revoke", params("revokedAt", Timestamp.from(now), "familyHash", family));
    }

    private String lockFamily(String tokenHash) {
        return sqlMapper.<String>list("lockFamily", params("tokenHash", tokenHash)).stream().findFirst().orElse(null);
    }
}
