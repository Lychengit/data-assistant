package com.djzy.assistant.agentweb.gateway;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import reactor.core.publisher.Mono;

/** 真实管理端、网关、接口服务及 PG；临时用户和角色仅用于本测试。 */
@EnabledIfEnvironmentVariable(named = "DA_LIVE_TEST", matches = "true")
class EndpointRevocationLiveTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();

    @Test void 已获取接口清单后撤权立即影响详情和统一调用() throws Exception {
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String username = "it_u_" + suffix, role = "it_r_" + suffix;
        String admin = login("admin", System.getenv("DA_LIVE_ADMIN_PASSWORD"));
        try (var db = DriverManager.getConnection(System.getenv("DA_TEST_PG_URL"),
                System.getenv("DA_TEST_PG_USER"), System.getenv("DA_TEST_PG_PASSWORD"))) {
            try {
                update(db, "INSERT INTO sys_user(username,password_hash,display_name,status) SELECT ?,password_hash,?,'active' FROM sys_user WHERE username='alice'", username, username);
                update(db, "INSERT INTO sys_role(role_code,role_name) VALUES (?,?)", role, role);
                update(db, "INSERT INTO sys_user_role(user_id,role_id) SELECT u.id,r.id FROM sys_user u,sys_role r WHERE u.username=? AND r.role_code=?", username, role);
                String user = login(username, System.getenv("DA_LIVE_USER_PASSWORD"));
                callAdmin("PUT", "/v1/admin/role-api", admin, Map.of("roleCode", role, "endpointCode", "doctor.list"));
                var plane = new GatewayToolPlane(new GatewayClient("http://127.0.0.1:8080",
                        new ServiceCredential("agent-service", System.getenv("DA_LIVE_GATEWAY_SECRET")), Duration.ofSeconds(2), Duration.ofSeconds(5)));
                var oldCatalog = plane.catalogFor(user);
                assertTrue(oldCatalog.find(GatewayToolPlane.CALL_TOOL).orElseThrow().description().contains("doctor.list"));
                assertEquals(ToolInvocationStatus.OK, invoke(plane, user, username, GatewayToolPlane.DETAILS_TOOL,
                        Map.of("endpointCode", "doctor.list")).status());
                assertEquals(ToolInvocationStatus.OK, invoke(plane, user, username, GatewayToolPlane.CALL_TOOL,
                        Map.of("endpointCode", "doctor.list", "args", Map.of())).status());
                callAdmin("DELETE", "/v1/admin/role-api?roleCode=" + role + "&endpointCode=doctor.list", admin, null);
                assertEquals(ToolInvocationStatus.DENIED, invoke(plane, user, username, GatewayToolPlane.DETAILS_TOOL,
                        Map.of("endpointCode", "doctor.list")).status());
                assertEquals(ToolInvocationStatus.DENIED, invoke(plane, user, username, GatewayToolPlane.CALL_TOOL,
                        Map.of("endpointCode", "doctor.list", "args", Map.of())).status());
            } finally {
                update(db, "DELETE FROM role_api WHERE role_id IN (SELECT id FROM sys_role WHERE role_code=?)", role);
                update(db, "DELETE FROM sys_user_role WHERE user_id IN (SELECT id FROM sys_user WHERE username=?)", username);
                update(db, "DELETE FROM refresh_token WHERE user_id=?", username);
                update(db, "DELETE FROM sys_user WHERE username=?", username);
                update(db, "DELETE FROM sys_role WHERE role_code=?", role);
            }
        }
    }

    private static void update(java.sql.Connection db, String sql, String... args) throws Exception {
        try (var stmt = db.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) stmt.setString(i + 1, args[i]);
            stmt.executeUpdate();
        }
    }
    private ToolInvocationResult invoke(GatewayToolPlane plane, String token, String user, String name, Map<String, Object> args) {
        return Mono.from(plane.invokerFor(token).invoke(new ToolInvocationRequest(name, args, user, "session", "turn", "trace",
                UUID.randomUUID().toString(), null, 0, Map.of()))).block(Duration.ofSeconds(15));
    }
    private String login(String username, String password) throws Exception {
        return mapper.readTree(callAdmin("POST", "/v1/auth/login", null, Map.of("username", username, "password", password))).path("token").asText();
    }
    private String callAdmin(String method, String path, String token, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8082" + path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return response.body();
    }
}
