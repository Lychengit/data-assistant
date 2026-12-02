package com.djzy.assistant.management;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.djzy.assistant.management.ManagementTestSupport.H2DialectConfig;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:mgmt-api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
    "spring.datasource.username=sa", "spring.datasource.password=", "spring.sql.init.mode=always",
    "spring.sql.init.schema-locations=classpath:schema-h2.sql",
    "management-service.secrets.login-token=" + ManagementTestSupport.jwtSecret
})
@AutoConfigureMockMvc
@Import(H2DialectConfig.class)
class ApiAdminTest {
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    private String admin;
    private String alice;

    @BeforeEach
    void setup() throws Exception {
        jdbc.update("UPDATE sys_api SET enabled = TRUE WHERE endpoint_code IN ('doctor.performance','doctor.list')");
        jdbc.update("DELETE FROM config_audit");
        admin = token(ManagementTestSupport.ADMIN, ManagementTestSupport.ADMIN_PASSWORD);
        alice = token(ManagementTestSupport.ALICE, ManagementTestSupport.ALICE_PASSWORD);
    }

    @Test
    void listAndEnableAreAdminOnly() throws Exception {
        assertEquals(401, status(get("/v1/admin/api")));
        assertEquals(403, status(get("/v1/admin/api").header(HttpHeaders.AUTHORIZATION, bearer(alice))));
        assertEquals(403, status(put("/v1/admin/api/doctor.list/enabled").param("enabled", "false")
                .header(HttpHeaders.AUTHORIZATION, bearer(alice))));
        List<Map<String, Object>> items = MAPPER.readValue(mvc.perform(get("/v1/admin/api")
                .header(HttpHeaders.AUTHORIZATION, bearer(admin))).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8), new TypeReference<>() {});
        assertTrue(items.stream().anyMatch(item -> "doctor.list".equals(item.get("endpointCode"))));
        assertFalse(items.getFirst().containsKey("paramSchema"));
        assertFalse(items.getFirst().containsKey("id"));
    }

    @Test
    void toggleUsesCodeAndAuditsOnlyChanges() throws Exception {
        jdbc.update("INSERT INTO role_api (role_id, api_id) SELECT id, 1 FROM sys_role WHERE role_code = 'boss'");
        MvcResult result = mvc.perform(put("/v1/admin/api/doctor.performance/enabled")
                .param("enabled", "false").header(HttpHeaders.AUTHORIZATION, bearer(admin))
                .header("X-Request-Id", "disable-1")).andReturn();
        assertEquals(200, result.getResponse().getStatus());
        assertEquals(false, MAPPER.readValue(result.getResponse().getContentAsString(), Map.class).get("enabled"));
        assertEquals(false, jdbc.queryForObject("SELECT enabled FROM sys_api WHERE endpoint_code = 'doctor.performance'", Boolean.class));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM role_api WHERE api_id=1", Long.class));
        assertEquals("sys_api:doctor.performance", jdbc.queryForObject("SELECT field FROM config_audit", String.class));
        assertEquals("disable-1", jdbc.queryForObject("SELECT request_id FROM config_audit", String.class));
        assertEquals(200, status(put("/v1/admin/api/doctor.performance/enabled").param("enabled", "false")
                .header(HttpHeaders.AUTHORIZATION, bearer(admin))));
        assertEquals(1L, jdbc.queryForObject("SELECT count(*) FROM config_audit", Long.class));
        assertEquals(400, status(put("/v1/admin/api/missing.code/enabled").param("enabled", "false")
                .header(HttpHeaders.AUTHORIZATION, bearer(admin))));
    }

    @Test
    void manualMetadataWritesAndDeletesAreUnavailable() throws Exception {
        long count = jdbc.queryForObject("SELECT count(*) FROM sys_api", Long.class);
        assertNotEquals(200, status(put("/v1/admin/api").contentType(MediaType.APPLICATION_JSON)
                .header(HttpHeaders.AUTHORIZATION, bearer(admin)).content("{\"service\":\"fake\"}")));
        assertNotEquals(200, status(delete("/v1/admin/api/1").header(HttpHeaders.AUTHORIZATION, bearer(admin))));
        assertEquals(count, jdbc.queryForObject("SELECT count(*) FROM sys_api", Long.class));
        assertEquals(0L, jdbc.queryForObject("SELECT count(*) FROM config_audit", Long.class));
    }

    private String token(String username, String password) throws Exception {
        MvcResult result = mvc.perform(post("/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                .content(MAPPER.writeValueAsString(Map.of("username", username, "password", password)))).andReturn();
        assertEquals(200, result.getResponse().getStatus());
        return String.valueOf(MAPPER.readValue(result.getResponse().getContentAsString(), Map.class).get("token"));
    }
    private int status(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }
    private static String bearer(String token) { return "Bearer " + token; }
}
