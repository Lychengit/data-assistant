package com.djzy.assistant.management.repo;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** 数据库技能的发布状态和接口绑定。 */
public final class JdbcSkillRepository implements SkillRepository {
    private final JdbcTemplate jdbc;
    private final String jsonCast;
    public JdbcSkillRepository(DataSource dataSource) { this(new JdbcTemplate(dataSource), true); }
    public JdbcSkillRepository(JdbcTemplate jdbc, boolean jsonbCast) {
        this.jdbc = jdbc;
        this.jsonCast = jsonbCast ? "::jsonb" : "";
    }

    @Override public List<SkillSummary> listSkills() {
        return jdbc.query("""
                SELECT s.skill_code, s.name, s.description, s.status, s.updated_at, MAX(p.revision) AS revision
                  FROM sys_skill s JOIN skill_definition_published p ON p.skill_code=s.skill_code
                 GROUP BY s.skill_code, s.name, s.description, s.status, s.updated_at
                 ORDER BY s.skill_code
                """, (rs, n) -> new SkillSummary(rs.getString("skill_code"), rs.getString("name"),
                rs.getString("description"), rs.getString("status"), Long.toString(rs.getLong("revision")),
                "published", rs.getTimestamp("updated_at").toInstant(), true));
    }
    @Override public Optional<SkillSummary> findSkill(String code) {
        return listSkills().stream().filter(s -> s.skillCode().equals(code)).findFirst();
    }
    @Override public List<String> listBoundEndpointCodes(String code) {
        return jdbc.queryForList("SELECT a.endpoint_code FROM skill_api sa JOIN sys_api a ON a.id=sa.api_id JOIN sys_skill s ON s.id=sa.skill_id WHERE s.skill_code=? AND sa.approved=TRUE ORDER BY a.id", String.class, code);
    }
    @Override public void publishSkill(String code, String name, String description, String schema, Instant time) {
        Timestamp now = Timestamp.from(time);
        Long count = jdbc.queryForObject("SELECT count(*) FROM sys_skill WHERE skill_code=?", Long.class, code);
        if (count != null && count > 0) {
            jdbc.update("UPDATE sys_skill SET name=?, description=?, param_schema=?" + jsonCast + ", status='active', updated_at=? WHERE skill_code=?", name, description, schema, now, code);
        } else {
            jdbc.update("INSERT INTO sys_skill (skill_code,name,description,owner_type,read_only,param_schema,status,created_at,updated_at) VALUES (?,?,?,'platform',TRUE,?" + jsonCast + ",'active',?,?)", code, name, description, schema, now, now);
        }
    }
    @Override public void replaceBoundEndpointCodes(String code, List<String> codes, String who, Instant time) {
        Long skillId = jdbc.queryForObject("SELECT id FROM sys_skill WHERE skill_code=?", Long.class, code);
        if (skillId == null) throw new IllegalArgumentException("技能不存在");
        jdbc.update("DELETE FROM skill_api WHERE skill_id=?", skillId);
        for (String endpoint : codes) {
            Long apiId = jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code=? AND enabled=TRUE", Long.class, endpoint);
            jdbc.update("INSERT INTO skill_api (skill_id,api_id,approved,approved_by,approved_at) VALUES (?,?,TRUE,?,?)", skillId, apiId, who, Timestamp.from(time));
        }
    }
    @Override public boolean setSkillEnabled(String code, boolean enabled) {
        return jdbc.update("UPDATE sys_skill SET status=?, updated_at=? WHERE skill_code=?", enabled ? "active" : "disabled", Timestamp.from(Instant.now()), code) > 0;
    }
}
