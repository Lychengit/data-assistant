package com.djzy.assistant.agentweb.gateway;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.storage.s3.ObjectStorageProperties;
import com.djzy.assistant.common.storage.s3.S3ObjectStorage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;

/** 显式启用时访问本机真实管理服务、网关和 MinIO。 */
@EnabledIfEnvironmentVariable(named = "DA_LIVE_TEST", matches = "true")
class SkillAttachmentLiveTest {
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void 管理端上传发布后Agent经真实网关授权读取MinIO并在撤权后拒绝() throws Exception {
        String admin = login("admin", System.getenv("DA_LIVE_ADMIN_PASSWORD"));
        String alice = login("alice", System.getenv("DA_LIVE_USER_PASSWORD"));
        JsonNode draft = json("POST", "/v1/admin/skill-drafts", admin,
                Map.of("name", "附件联调", "description", "验证附件", "content", "运行脚本", "endpointCodes", new String[0]));
        String code = draft.path("skillCode").asText();
        long revision = draft.path("revision").asLong();
        String file = "print('attachment live test')\n";
        revision = upload(admin, code, revision, "analysis.py", file.getBytes(StandardCharsets.UTF_8));
        json("POST", "/v1/admin/skill-drafts/" + code + "/publish", admin, Map.of("revision", revision));
        ObjectStorageProperties properties = new ObjectStorageProperties();
        properties.getS3().setEndpoint("http://127.0.0.1:9000");
        properties.getS3().setAccessKey(System.getenv("DA_LIVE_S3_USER"));
        properties.getS3().setSecretKey(System.getenv("DA_LIVE_S3_PASSWORD"));
        properties.getS3().setBucket(System.getenv("DA_LIVE_S3_BUCKET"));
        try (var storage = S3ObjectStorage.from(properties)) {
            var gateway = new GatewayClient("http://127.0.0.1:8080",
                    new ServiceCredential("agent-service", System.getenv("DA_LIVE_GATEWAY_SECRET")), Duration.ofSeconds(2), Duration.ofSeconds(5));
            var reader = new SkillAttachmentReader(gateway, storage);
            var plane = new GatewayToolPlane(gateway, new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12"));
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () -> reader.read(alice, code)).status());
            json("PUT", "/v1/admin/role-skill", admin, Map.of("roleCode", "boss", "skillCode", code));
            try {
                var cachedTools = plane.catalogFor(alice);
                assertTrue(cachedTools.find(GatewayToolPlane.SKILL_DETAILS_TOOL).orElseThrow().description().contains(code));
                assertTrue(cachedTools.find(GatewayToolPlane.SCRIPT_TOOL).isPresent());
                var attachment = reader.read(alice, code);
                assertEquals(revision, attachment.revision());
                assertEquals("analysis.py", attachment.filename());
                assertEquals(file, new String(attachment.bytes(), StandardCharsets.UTF_8));
                json("PUT", "/v1/admin/skill/" + code + "/enabled", admin, Map.of("enabled", false));
                try {
                    assertEquals(ToolInvocationStatus.DENIED, invoke(plane, alice, GatewayToolPlane.SKILL_DETAILS_TOOL,
                            Map.of("skillCode", code)).status());
                    assertEquals(ToolInvocationStatus.DENIED, invoke(plane, alice, GatewayToolPlane.SCRIPT_TOOL,
                            Map.of("skillCode", code, "script", "analysis.py", "args", java.util.List.of())).status());
                } finally {
                    json("PUT", "/v1/admin/skill/" + code + "/enabled", admin, Map.of("enabled", true));
                }
                assertEquals(ToolInvocationStatus.OK, invoke(plane, alice, GatewayToolPlane.SKILL_DETAILS_TOOL,
                        Map.of("skillCode", code)).status());
                assertEquals("analysis.py", reader.read(alice, code).filename());
                if ("true".equals(System.getenv("DA_LIVE_DOCKER"))) {
                    var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12");
                    assertTrue(runner.run(alice, code, "analysis.py", java.util.List.of()).contains("attachment live test"));
                }
                var bytes = new java.io.ByteArrayOutputStream();
                try (var zip = new java.util.zip.ZipOutputStream(bytes)) {
                    zip.putNextEntry(new java.util.zip.ZipEntry("work/main.py"));
                    zip.write("import helper\nprint(helper.value())\n".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                    zip.putNextEntry(new java.util.zip.ZipEntry("work/helper.py"));
                    zip.write("def value(): return 'MULTI_SCRIPT_OK'\n".getBytes(StandardCharsets.UTF_8));
                    zip.closeEntry();
                }
                long newRevision = upload(admin, code, revision, "scripts.zip", bytes.toByteArray());
                assertEquals("analysis.py", reader.read(alice, code).filename());
                json("POST", "/v1/admin/skill-drafts/" + code + "/publish", admin, Map.of("revision", newRevision));
                assertEquals("scripts.zip", reader.read(alice, code).filename());
                if ("true".equals(System.getenv("DA_LIVE_DOCKER"))) {
                    var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12");
                    assertTrue(runner.run(alice, code, "work/main.py", java.util.List.of()).contains("MULTI_SCRIPT_OK"));
                }
            } finally {
                json("DELETE", "/v1/admin/role-skill?roleCode=boss&skillCode=" + code, admin, null);
            }
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () -> reader.read(alice, code)).status());
            var details = new ToolInvocationRequest(GatewayToolPlane.SKILL_DETAILS_TOOL, Map.of("skillCode", code),
                    "alice", "stale-session", "turn", "trace", "request", null, 0, Map.of());
            assertEquals(ToolInvocationStatus.DENIED, reactor.core.publisher.Mono.from(plane.invokerFor(alice).invoke(details)).block().status());
            var script = new ToolInvocationRequest(GatewayToolPlane.SCRIPT_TOOL,
                    Map.of("skillCode", code, "script", "work/main.py", "args", java.util.List.of()),
                    "alice", "stale-session", "turn", "trace", "request", null, 0, Map.of());
            assertEquals(ToolInvocationStatus.DENIED, reactor.core.publisher.Mono.from(plane.invokerFor(alice).invoke(script)).block().status());
        }
    }

    private static com.djzy.assistant.spi.tool.ToolInvocationResult invoke(GatewayToolPlane plane, String token,
            String tool, Map<String, Object> args) {
        var request = new ToolInvocationRequest(tool, args, "alice", "stale-session", "turn", "trace", "request", null, 0, Map.of());
        return reactor.core.publisher.Mono.from(plane.invokerFor(token).invoke(request)).block(Duration.ofSeconds(15));
    }

    private long upload(String token, String code, long revision, String name, byte[] file) throws Exception {
        String boundary = "----test" + UUID.randomUUID().toString().replace("-", "");
        var multipart = new java.io.ByteArrayOutputStream();
        multipart.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"" + name + "\"\r\n"
                + "Content-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        multipart.write(file);
        multipart.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8082/v1/admin/skill-drafts/" + code + "/attachment?revision=" + revision))
                .header("Authorization", "Bearer " + token).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipart.toByteArray())).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body()).path("revision").asLong();
    }

    private String login(String user, String password) throws Exception {
        return json("POST", "/v1/auth/login", null, Map.of("username", user, "password", password)).path("token").asText();
    }

    private JsonNode json(String method, String path, String token, Object body) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:8082" + path)).header("Content-Type", "application/json");
        if (token != null) builder.header("Authorization", "Bearer " + token);
        builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }
}
