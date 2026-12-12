package com.djzy.assistant.gateway.web;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.sql.DataSource;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.jdbc.core.JdbcTemplate;

class SkillDefinitionControllerTest {
    @Test void 查询摘要及详情均重新授权_停用和撤权立即失效() {
        String code = "skill_0123456789abcdef0123456789abcdef";
        var data = new JdbcDataSource();
        data.setURL("jdbc:h2:mem:skill-definition-" + java.util.UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
        var jdbc = new JdbcTemplate(data);
        jdbc.execute("CREATE TABLE sys_skill (skill_code VARCHAR(64), status VARCHAR(20))");
        jdbc.execute("CREATE TABLE skill_definition_published (skill_code VARCHAR(64), revision BIGINT, name VARCHAR(128), description CLOB, content CLOB, when_to_use CLOB, when_not_to_use CLOB, examples CLOB, attachment_name VARCHAR(255), attachment_key VARCHAR(1024))");
        jdbc.update("INSERT INTO sys_skill VALUES (?, 'active')", code);
        jdbc.update("INSERT INTO skill_definition_published VALUES (?,1,'旧技能','旧说明','旧内容','[]','[]','[]','old.py','old-key')", code);
        jdbc.update("INSERT INTO skill_definition_published VALUES (?,2,'新技能','说明','完整步骤','[\"绩效\"]','[]','[\"问题示例\"]','new.py','new-key')", code);
        jdbc.execute("ALTER TABLE skill_definition_published ADD COLUMN script_contract CLOB");
        AuthorizationService auth = mock(AuthorizationService.class);
        when(auth.viewableSkills("alice")).thenReturn(Set.of(code));
        when(auth.viewableSkills("bob")).thenReturn(Set.of());
        var beans = new StaticListableBeanFactory(Map.of("skillDataSource", data));
        var controller = new SkillDefinitionController(auth, beans.getBeanProvider(DataSource.class), new ObjectMapper(),
                mock(com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog.class));
        var summaries = controller.summaries(UserContext.of("alice"));
        @SuppressWarnings("unchecked") var values = (List<SkillDefinitionController.Summary>) ((Map<?, ?>) summaries.getBody()).get("skills");
        assertEquals(1, values.size());
        assertEquals("新技能", values.getFirst().name());
        assertFalse(values.toString().contains("完整步骤"));
        var request = new SkillDefinitionController.Request(code);
        var allowed = controller.resolve(UserContext.of("alice"), request);
        assertEquals(200, allowed.getStatusCode().value());
        assertEquals("完整步骤", ((SkillDefinitionController.Detail) allowed.getBody()).content());
        var attachment = controller.resolveAttachment(UserContext.of("alice"), request);
        assertEquals(200, attachment.getStatusCode().value());
        assertEquals("new-key", ((SkillDefinitionController.Attachment) attachment.getBody()).objectKey());
        assertEquals(404, controller.resolveAttachment(UserContext.of("bob"), request).getStatusCode().value());
        assertEquals(404, controller.resolve(UserContext.of("bob"), request).getStatusCode().value());
        when(auth.viewableSkills("alice")).thenReturn(Set.of());
        assertEquals(404, controller.resolve(UserContext.of("alice"), request).getStatusCode().value());
        assertEquals(404, controller.resolveAttachment(UserContext.of("alice"), request).getStatusCode().value());
        when(auth.viewableSkills("alice")).thenReturn(Set.of(code));
        jdbc.update("INSERT INTO skill_definition_published VALUES (?,3,'无附件','说明','步骤','[]','[]','[]',NULL,NULL,NULL)", code);
        assertEquals(404, controller.resolveAttachment(UserContext.of("alice"), request).getStatusCode().value());
        jdbc.update("UPDATE sys_skill SET status='disabled' WHERE skill_code=?", code);
        assertEquals(404, controller.resolve(UserContext.of("alice"), request).getStatusCode().value());
        assertEquals(404, controller.resolveAttachment(UserContext.of("alice"), request).getStatusCode().value());
    }
}
