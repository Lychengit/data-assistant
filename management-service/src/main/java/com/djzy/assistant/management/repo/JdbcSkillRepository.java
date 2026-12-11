package com.djzy.assistant.management.repo;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;

/** 数据库技能的发布状态和接口绑定。 */
public final class JdbcSkillRepository implements SkillRepository {
    private final SqlMapper sqlMapper;
    private final boolean jsonbCast;
    public JdbcSkillRepository(DataSource dataSource) { this(dataSource, true); }
    public JdbcSkillRepository(DataSource dataSource, boolean jsonbCast) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcSkillRepository.class);
        this.jsonbCast = jsonbCast;
    }

    @Override public List<SkillSummary> listSkills() {
        return sqlMapper.rows("list", params(), rs -> new SkillSummary(rs.getString("skill_code"), rs.getString("name"),
                rs.getString("description"), rs.getString("status"), Long.toString(rs.getLong("revision")),
                "published", rs.getTimestamp("updated_at").toInstant(), true));
    }
    @Override public Optional<SkillSummary> findSkill(String code) {
        return listSkills().stream().filter(s -> s.skillCode().equals(code)).findFirst();
    }
    @Override public List<String> listBoundEndpointCodes(String code) {
        return sqlMapper.<String>list("listApprovedEndpoints", params("code", code));
    }
    @Override public void publishSkill(String code, String name, String description, String schema, Instant time) {
        Timestamp now = Timestamp.from(time);
        Long count = sqlMapper.<Long>one("countSkill", params("code", code));
        if (count != null && count > 0) {
            sqlMapper.write("updateSkill", params(
                    "jsonbCast", jsonbCast,
                    "name", name,
                    "description", description,
                    "schema", schema,
                    "now", now,
                    "code", code));
        } else {
            sqlMapper.write("insertSkill", params(
                    "jsonbCast", jsonbCast,
                    "code", code,
                    "name", name,
                    "description", description,
                    "schema", schema,
                    "createdAt", now,
                    "updatedAt", now));
        }
    }
    @Override public void replaceBoundEndpointCodes(String code, List<String> codes, String who, Instant time) {
        Long skillId = sqlMapper.<Long>one("findSkillId", params("code", code));
        if (skillId == null) throw new IllegalArgumentException("技能不存在");
        sqlMapper.write("clearBindings", params("skillId", skillId));
        for (String endpoint : codes) {
            Long apiId = sqlMapper.<Long>one("findEnabledEndpointId", params("endpoint", endpoint));
            sqlMapper.write("addBinding", params("skillId", skillId, "apiId", apiId, "who", who, "approvedAt", Timestamp.from(time)));
        }
    }
    @Override public boolean setSkillEnabled(String code, boolean enabled) {
        return sqlMapper.write("setStatus", params("status", enabled ? "active" : "disabled", "updatedAt", Timestamp.from(Instant.now()), "code", code)) > 0;
    }
}
