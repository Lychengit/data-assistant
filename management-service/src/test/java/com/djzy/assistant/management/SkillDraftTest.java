package com.djzy.assistant.management;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import com.djzy.assistant.management.ManagementTestSupport.H2DialectConfig;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.persistence.JdbcPermissionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:mgmt-draft;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.sql.init.mode=always",
    "spring.sql.init.schema-locations=classpath:schema-h2.sql",
    "management-service.secrets.login-token=" + ManagementTestSupport.jwtSecret
})
@AutoConfigureMockMvc
@Import(H2DialectConfig.class)
class SkillDraftTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    String admin;
    String alice;
    @BeforeEach void setup() throws Exception {
        jdbc.update("DELETE FROM skill_api WHERE skill_id IN (SELECT id FROM sys_skill WHERE skill_code LIKE 'skill_%')");
        jdbc.update("DELETE FROM role_skill WHERE skill_id IN (SELECT id FROM sys_skill WHERE skill_code LIKE 'skill_%')");
        jdbc.update("DELETE FROM sys_skill WHERE skill_code LIKE 'skill_%'");
        jdbc.update("DELETE FROM skill_definition_published");
        jdbc.update("DELETE FROM skill_definition_draft");
        jdbc.update("DELETE FROM config_audit");
        admin = login(ManagementTestSupport.ADMIN, ManagementTestSupport.ADMIN_PASSWORD);
        alice = login(ManagementTestSupport.ALICE, ManagementTestSupport.ALICE_PASSWORD);
    }
    @Test void 附件仅管理员可上传且发布快照保留原版本() throws Exception {
        var created = mvc.perform(post("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"测试\",\"description\":\"描述\",\"content\":\"执行步骤\"}"))
                .andReturn().getResponse();
        String code = MAPPER.readTree(created.getContentAsString(StandardCharsets.UTF_8)).get("skillCode").asText();
        String path = "/v1/admin/skill-drafts/" + code + "/attachment";
        var script = new MockMultipartFile("file", "main.py", "text/x-python", "print(1)".getBytes(StandardCharsets.UTF_8));
        assertEquals(403, mvc.perform(multipart(path).file(script).param("revision", "1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + alice)).andReturn().getResponse().getStatus());
        var response = mvc.perform(multipart(path).file(script).param("revision", "1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        assertEquals("main.py", MAPPER.readTree(response.getContentAsString(StandardCharsets.UTF_8)).get("attachmentName").asText());
        assertEquals(400, mvc.perform(multipart(path).file(script).param("revision", "1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse().getStatus());
        assertEquals(200, mvc.perform(post("/v1/admin/skill-drafts/" + code + "/publish").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":2}")).andReturn().getResponse().getStatus());
        String firstKey = jdbc.queryForObject("SELECT attachment_key FROM skill_definition_published WHERE skill_code=? AND revision=2", String.class, code);
        assertNotNull(firstKey);
        var second = new MockMultipartFile("file", "other.py", "text/x-python", "print(2)".getBytes(StandardCharsets.UTF_8));
        assertEquals(200, mvc.perform(multipart(path).file(second).param("revision", "2")
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse().getStatus());
        assertEquals(firstKey, jdbc.queryForObject("SELECT attachment_key FROM skill_definition_published WHERE skill_code=? AND revision=2", String.class, code));
        assertNotEquals(firstKey, jdbc.queryForObject("SELECT attachment_key FROM skill_definition_draft WHERE skill_code=?", String.class, code));
    }
    @Test void draftDoesNotGrantAndConcurrentEditIsRejected() throws Exception {
        String body = "{\"name\":\"绩效分析\",\"description\":\"分析\",\"content\":\"查询\",\"whenToUse\":[\"查询绩效\"],\"endpointCodes\":[\"doctor.performance\"]}";
        assertEquals(403, mvc.perform(post("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + alice)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus());
        var result = mvc.perform(post("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        assertEquals(200, result.getStatus());
        var draft = MAPPER.readValue(result.getContentAsString(StandardCharsets.UTF_8), Map.class);
        String code = (String) draft.get("skillCode");
        assertTrue(code.matches("skill_[a-f0-9]{32}"));
        assertEquals(1, ((Number) draft.get("revision")).intValue());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM sys_skill WHERE skill_code = ?", Long.class, code));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM skill_api a JOIN sys_skill s ON s.id = a.skill_id WHERE s.skill_code = ?", Long.class, code));
        assertEquals(403, mvc.perform(get("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + alice))
                .andReturn().getResponse().getStatus());
        var listing = mvc.perform(get("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin))
                .andReturn().getResponse();
        assertEquals(200, listing.getStatus());
        var summaries = MAPPER.readTree(listing.getContentAsString(StandardCharsets.UTF_8));
        assertEquals(code, summaries.get(0).get("skillCode").asText());
        assertFalse(summaries.get(0).has("content"));
        String update = "{\"name\":\"更新\",\"endpointCodes\":[\"doctor.list\"],\"revision\":1}";
        assertEquals(200, mvc.perform(put("/v1/admin/skill-drafts/" + code).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(update)).andReturn().getResponse().getStatus());
        assertEquals(400, mvc.perform(put("/v1/admin/skill-drafts/" + code).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(update)).andReturn().getResponse().getStatus());
        assertEquals(2L, jdbc.queryForObject("SELECT revision FROM skill_definition_draft WHERE skill_code = ?", Long.class, code));
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM config_audit", Long.class));
    }
    @Test void unknownEndpointCannotBecomeADraftBinding() throws Exception {
        String body = "{\"name\":\"测试\",\"endpointCodes\":[\"unknown.api\"]}";
        assertEquals(400, mvc.perform(post("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse().getStatus());
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM skill_definition_draft", Long.class));
    }
    @Test void publishIsAtomicVersionedAndDoesNotGrantRoles() throws Exception {
        String body = "{\"name\":\"绩效\",\"description\":\"分析\",\"content\":\"第一版步骤\",\"endpointCodes\":[\"doctor.performance\"]}";
        var created = mvc.perform(post("/v1/admin/skill-drafts").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(body)).andReturn().getResponse();
        String code = MAPPER.readTree(created.getContentAsString(StandardCharsets.UTF_8)).get("skillCode").asText();
        String path = "/v1/admin/skill-drafts/" + code + "/publish";
        assertEquals(403, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + alice)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")).andReturn().getResponse().getStatus());
        assertEquals(200, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")).andReturn().getResponse().getStatus());
        assertEquals(200, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")).andReturn().getResponse().getStatus());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM skill_definition_published WHERE skill_code=?", Long.class, code));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM skill_api a JOIN sys_skill s ON s.id=a.skill_id WHERE s.skill_code=? AND a.approved=TRUE", Long.class, code));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM role_skill r JOIN sys_skill s ON s.id=r.skill_id WHERE s.skill_code=?", Long.class, code));
        int oldBindingStatus = mvc.perform(put("/v1/admin/skill/" + code + "/apis").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"boundEndpointCodes\":[\"doctor.list\"]}")).andReturn().getResponse().getStatus();
        assertTrue(oldBindingStatus == 404 || oldBindingStatus == 405);
        var bytes = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("manifest.json"));
            zip.write(MAPPER.writeValueAsBytes(Map.of("id", code, "name", "冲突", "description", "旧包")));
            zip.closeEntry();
        }
        int uploadStatus = mvc.perform(multipart("/v1/admin/skill/upload")
                .file(new MockMultipartFile("file", "skill.zip", "application/zip", bytes.toByteArray()))
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse().getStatus();
        assertTrue(uploadStatus == 404 || uploadStatus == 405);
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME=?", Long.class, "SYS_SKILL_VERSION"));
        var permissions = new AuthorizationService(new JdbcPermissionRepository(jdbc.getDataSource()));
        assertFalse(permissions.canTrigger("alice", code));
        assertEquals(200, mvc.perform(put("/v1/admin/role-skill").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(MAPPER.writeValueAsString(Map.of("roleCode", "boss", "skillCode", code))))
                .andReturn().getResponse().getStatus());
        assertTrue(permissions.canTrigger("alice", code));
        assertTrue(permissions.decideApiCall("alice", 1L, code).allowed());
        assertFalse(permissions.decideApiCall("alice", 2L, code).allowed());
        String enabledPath = "/v1/admin/skill/" + code + "/enabled";
        assertEquals(200, mvc.perform(put(enabledPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false}")).andReturn().getResponse().getStatus());
        assertEquals("disabled", jdbc.queryForObject("SELECT status FROM sys_skill WHERE skill_code=?", String.class, code));
        assertFalse(permissions.canTrigger("alice", code));
        assertFalse(permissions.decideApiCall("alice", 1L, code).allowed());
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM skill_api a JOIN sys_skill s ON s.id=a.skill_id WHERE s.skill_code=? AND a.approved=TRUE", Long.class, code));
        assertEquals(200, mvc.perform(put(enabledPath).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":true}")).andReturn().getResponse().getStatus());
        assertEquals("active", jdbc.queryForObject("SELECT status FROM sys_skill WHERE skill_code=?", String.class, code));
        assertTrue(permissions.decideApiCall("alice", 1L, code).allowed());
        String edit = "{\"name\":\"绩效\",\"description\":\"分析\",\"content\":\"第二版步骤\",\"endpointCodes\":[\"doctor.list\"],\"revision\":1}";
        assertEquals(200, mvc.perform(put("/v1/admin/skill-drafts/" + code).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content(edit)).andReturn().getResponse().getStatus());
        assertEquals("第一版步骤", jdbc.queryForObject("SELECT content FROM skill_definition_published WHERE skill_code=?", String.class, code));
        assertEquals(400, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":1}")).andReturn().getResponse().getStatus());
        jdbc.update("UPDATE sys_api SET enabled=FALSE WHERE endpoint_code='doctor.list'");
        try {
            assertEquals(400, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                    .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":2}")).andReturn().getResponse().getStatus());
            assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM skill_definition_published WHERE skill_code=?", Long.class, code));
            assertEquals("doctor.performance", jdbc.queryForObject("SELECT a.endpoint_code FROM skill_api sa JOIN sys_api a ON a.id=sa.api_id JOIN sys_skill s ON s.id=sa.skill_id WHERE s.skill_code=?", String.class, code));
        } finally { jdbc.update("UPDATE sys_api SET enabled=TRUE WHERE endpoint_code='doctor.list'"); }
        assertEquals(200, mvc.perform(post(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)
                .contentType(MediaType.APPLICATION_JSON).content("{\"revision\":2}")).andReturn().getResponse().getStatus());
        assertEquals(2L, jdbc.queryForObject("SELECT count(*) FROM skill_definition_published WHERE skill_code=?", Long.class, code));
        assertFalse(permissions.decideApiCall("alice", 1L, code).allowed());
        assertTrue(permissions.decideApiCall("alice", 2L, code).allowed());
        assertEquals(200, mvc.perform(delete("/v1/admin/role-skill").param("roleCode", "boss").param("skillCode", code)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse().getStatus());
        assertFalse(permissions.canTrigger("alice", code));
        assertFalse(permissions.decideApiCall("alice", 2L, code).allowed());
        var skillList = mvc.perform(get("/v1/admin/skill").header(HttpHeaders.AUTHORIZATION, "Bearer " + admin)).andReturn().getResponse();
        var skill = MAPPER.readTree(skillList.getContentAsString(StandardCharsets.UTF_8));
        var published = java.util.stream.StreamSupport.stream(skill.spliterator(), false)
                .filter(item -> code.equals(item.path("skillCode").asText())).findFirst().orElseThrow();
        assertTrue(published.path("databaseSkill").asBoolean());
        assertEquals("2", published.path("latestVersion").asText());
        assertEquals("published", published.path("latestStatus").asText());
    }
    private String login(String username, String password) throws Exception {
        var response = mvc.perform(post("/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("username", username, "password", password)))).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        return (String) MAPPER.readValue(response.getContentAsString(), Map.class).get("token");
    }
}
