package com.djzy.assistant.management;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.management.service.SkillDraftService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

/** 需先在隔离 PostgreSQL 上执行项目迁移；不会连接默认开发库。 */
@EnabledIfEnvironmentVariable(named = "DA_TEST_PG_URL", matches = ".+")
@SpringBootTest(properties = {
        "spring.datasource.url=${DA_TEST_PG_URL}",
        "spring.datasource.username=${DA_TEST_PG_USER}",
        "spring.datasource.password=${DA_TEST_PG_PASSWORD}",
        "spring.sql.init.mode=never",
        "management-service.secrets.login-token=" + ManagementTestSupport.jwtSecret
})
class SkillDraftPostgresTest {
    @Autowired SkillDraftService drafts;
    @Autowired AuthorizationService authorization;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectStorage storage;

    @Test @Transactional
    void 附件与发布版本保存在Postgres并保留已发布引用() {
        var draft = drafts.create(new SkillDraftService.Input("脚本测试", "分析", "执行脚本",
                List.of(), List.of(), List.of(), List.of(), null), "admin");
        var attached = drafts.attach(draft.skillCode(), draft.revision(), "analysis.py", "print(1)".getBytes(java.nio.charset.StandardCharsets.UTF_8), "admin");
        assertEquals("analysis.py", attached.scriptEntries().getFirst().path());
        var authored = new com.djzy.assistant.common.skill.SkillScriptContract.Entry("analysis.py", "ignored", List.of(), "标准输出为汇总结果");
        attached = drafts.update(draft.skillCode(), new SkillDraftService.Input(attached.name(), attached.description(), attached.content(),
                attached.whenToUse(), attached.whenNotToUse(), attached.examples(), attached.endpointCodes(), attached.revision(), List.of(authored)), "admin");
        assertEquals("python3", attached.scriptEntries().getFirst().interpreter());
        String key = jdbc.queryForObject("SELECT attachment_key FROM skill_definition_draft WHERE skill_code=?", String.class, draft.skillCode());
        assertTrue(storage.exists(key));
        assertArrayEquals("print(1)".getBytes(java.nio.charset.StandardCharsets.UTF_8), storage.get(key).orElseThrow());
        drafts.publish(draft.skillCode(), attached.revision(), "admin");
        assertTrue(jdbc.queryForObject("SELECT script_contract FROM skill_definition_published WHERE skill_code=? AND revision=?",
                String.class, draft.skillCode(), attached.revision()).contains("标准输出为汇总结果"));
        assertEquals(key, jdbc.queryForObject("SELECT attachment_key FROM skill_definition_published WHERE skill_code=? AND revision=?", String.class, draft.skillCode(), attached.revision()));
        drafts.detach(draft.skillCode(), attached.revision(), "admin");
        assertEquals(key, jdbc.queryForObject("SELECT attachment_key FROM skill_definition_published WHERE skill_code=? AND revision=?", String.class, draft.skillCode(), attached.revision()));
        assertNull(drafts.get(draft.skillCode()).attachmentName());
    }

    @Test @Transactional
    void 发布版本与接口绑定在Postgres中生效并随撤权关闭() {
        var first = drafts.create(new SkillDraftService.Input("绩效分析", "查询绩效", "读取绩效数据",
                List.of("查询绩效"), List.of(), List.of(), List.of("doctor.performance"), null), "admin");
        assertFalse(authorization.canTrigger("alice", first.skillCode()));
        drafts.publish(first.skillCode(), first.revision(), "admin");
        Long roleId = jdbc.queryForObject("SELECT id FROM sys_role WHERE role_code='boss'", Long.class);
        Long skillId = jdbc.queryForObject("SELECT id FROM sys_skill WHERE skill_code=?", Long.class, first.skillCode());
        Long performanceId = jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code='doctor.performance'", Long.class);
        Long listId = jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code='doctor.list'", Long.class);
        jdbc.update("INSERT INTO role_skill (role_id, skill_id, can_view) VALUES (?, ?, TRUE)", roleId, skillId);
        assertTrue(authorization.canTrigger("alice", first.skillCode()));
        assertTrue(authorization.decideApiCall("alice", performanceId, first.skillCode()).allowed());
        assertFalse(authorization.decideApiCall("alice", listId, first.skillCode()).allowed());

        var second = drafts.update(first.skillCode(), new SkillDraftService.Input("名单分析", "查询名单", "读取名单",
                List.of(), List.of(), List.of(), List.of("doctor.list"), first.revision()), "admin");
        assertTrue(authorization.decideApiCall("alice", performanceId, first.skillCode()).allowed());
        drafts.publish(first.skillCode(), second.revision(), "admin");
        assertEquals(2L, jdbc.queryForObject("SELECT MAX(revision) FROM skill_definition_published WHERE skill_code=?", Long.class, first.skillCode()));
        assertFalse(authorization.decideApiCall("alice", performanceId, first.skillCode()).allowed());
        assertTrue(authorization.decideApiCall("alice", listId, first.skillCode()).allowed());
        jdbc.update("DELETE FROM role_skill WHERE role_id=? AND skill_id=?", roleId, skillId);
        assertFalse(authorization.canTrigger("alice", first.skillCode()));
        assertFalse(authorization.decideApiCall("alice", listId, first.skillCode()).allowed());
    }
}
