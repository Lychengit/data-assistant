package com.djzy.assistant.agentstate;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/** 登录名仅用来找当前账号。只有账号主键一致的会话才能进入列表和原文查询。 */
public final class SessionOwnership {
    private final SqlMapper sql;

    public SessionOwnership(DataSource source) {
        sql = new SqlMapper(source, SessionOwnership.class);
    }

    public void register(String username, String sessionId) {
        if (sql.write("register", Map.of("username", username, "sessionId", sessionId)) != 1) {
            throw new IllegalStateException("用户不存在或已停用");
        }
    }

    public boolean owns(String username, String sessionId) {
        return Boolean.TRUE.equals(sql.one("owns", Map.of("username", username, "sessionId", sessionId)));
    }

    /** 登录名可复用，工作区必须绑定已经通过会话归属校验的账号主键。 */
    public Long ownerId(String username, String sessionId) {
        return sql.one("ownerId", Map.of("username", username, "sessionId", sessionId));
    }

    public List<String> sessions(String username) {
        return sql.list("sessions", Map.of("username", username));
    }

    public record Pending(String username, String sessionId) {}

    public List<Pending> pending() {
        return sql.list("pending", Map.of());
    }

    public void imported(String sessionId) {
        sql.write("imported", Map.of("sessionId", sessionId));
    }
}
