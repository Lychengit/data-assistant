package com.djzy.assistant.agentweb.gateway;


import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.SignatureHeaders;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner;
import com.djzy.assistant.spi.tool.EndpointToolPolicy;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvocationStatus;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

class UnifiedReadToolTest {
    private HttpServer server;
    private GatewayToolPlane plane;
    private final List<String> calls = new CopyOnWriteArrayList<>();
    private volatile int callStatus = 200;
    private volatile String skillDirectory = "{\"skills\":[]}";
    private volatile String directory = "{\"skills\":[\"doctor_skill\"],\"endpoints\":["
            + "{\"endpointCode\":\"doctor.list\",\"name\":\"医生名单\",\"summary\":\"查询名单\",\"write\":false},"
            + "{\"endpointCode\":\"doctor.export.upload\",\"name\":\"导出文件上传\",\"summary\":\"保存文件\",\"write\":true},"
            + "{\"endpointCode\":\"doctor.upload\",\"name\":\"上传\",\"summary\":\"上传文件\",\"write\":true}],"
            + "\"skillEndpoints\":{\"doctor_skill\":[\"doctor.list\"]}}";
    private volatile String response = "{\"httpPath\":\"/doctor/list\",\"rows\":[{\"id\":1}],"
            + "\"provenance\":{\"service\":\"interface-doctor\",\"httpPath\":\"/doctor/list\",\"basis\":\"口径\"}}";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(GatewayToolPlane.CATALOG_PATH, exchange -> respond(exchange, 200, directory));
        server.createContext(GatewayToolPlane.SKILLS_PATH, exchange -> {
            if (exchange.getRequestURI().getPath().equals(GatewayToolPlane.SKILL_DETAILS_PATH)) {
                record(exchange);
                respond(exchange, callStatus, "{\"skillCode\":\"skill_0123456789abcdef0123456789abcdef\",\"content\":\"查询接口并汇总\",\"revision\":2,\"hasAttachment\":true}");
            } else respond(exchange, 200, skillDirectory);
        });
        server.createContext(GatewayToolPlane.DETAILS_PATH, exchange -> {
            record(exchange);
            respond(exchange, 200, "{\"endpointCode\":\"doctor.list\",\"paramSchema\":{\"properties\":{\"dept\":{\"type\":\"string\"}}}}");
        });
        server.createContext(GatewayToolPlane.ENDPOINT_CALL_PATH, exchange -> {
            record(exchange);
            respond(exchange, callStatus, response);
        });
        server.start();
        plane = new GatewayToolPlane(new GatewayClient("http://127.0.0.1:" + server.getAddress().getPort(),
                new ServiceCredential("agent-service", "test-secret"), Duration.ofSeconds(2), Duration.ofSeconds(5)));
    }

    @AfterEach void tearDown() { server.stop(0); }

    @Test
    void 只读接口以编码选择并按需读取详情() {
        var tools = plane.catalogFor("user-token");
        assertThat(tools.all()).extracting(spec -> spec.name())
                .containsExactly(GatewayToolPlane.DETAILS_TOOL, GatewayToolPlane.CALL_TOOL);
        assertThat(tools.find(GatewayToolPlane.CALL_TOOL).orElseThrow().description())
                .contains("doctor.list", "doctor.upload", "可直接调用").doesNotContain("dept");
        var tags = tools.find(GatewayToolPlane.CALL_TOOL).orElseThrow().tags();
        assertThat(tags).contains("endpoint-read:doctor.list", "endpoint-write:doctor.upload");
        assertThat(EndpointToolPolicy.allowsSandboxUpload(tags, "doctor.export.upload")).isTrue();
        assertThat(EndpointToolPolicy.allowsSandboxUpload(tags, "doctor.upload")).isFalse();
        assertThat(EndpointToolPolicy.allowsSandboxUpload(tags, "doctor.list")).isFalse();
        ToolInvocationResult details = invoke(GatewayToolPlane.DETAILS_TOOL, Map.of("endpointCode", "doctor.list"));
        assertThat(details.status()).isEqualTo(ToolInvocationStatus.OK);
        assertThat(details.content()).contains("dept");
        assertThat(calls).singleElement().asString().contains("doctor.list").doesNotContain("userId", "httpPath");
    }

    @Test
    void 数据库技能摘要可选_详情按需请求且撤权时拒绝() {
        String code = "skill_0123456789abcdef0123456789abcdef";
        skillDirectory = "{\"skills\":[{\"skillCode\":\"" + code + "\",\"name\":\"绩效分析\",\"description\":\"分析绩效\","
                + "\"whenToUse\":[\"查询绩效\"],\"whenNotToUse\":[]}]}";
        var tools = plane.catalogFor("user-token");
        assertThat(tools.find(GatewayToolPlane.SKILL_DETAILS_TOOL).orElseThrow().description())
                .contains(code, "查询绩效").doesNotContain("查询接口并汇总");
        assertThat(calls).isEmpty();
        assertThat(invoke(GatewayToolPlane.SKILL_DETAILS_TOOL, Map.of("skillCode", code)).content()).contains("查询接口并汇总");
        callStatus = 404;
        assertThat(invoke(GatewayToolPlane.SKILL_DETAILS_TOOL, Map.of("skillCode", code)).status()).isEqualTo(ToolInvocationStatus.DENIED);
    }

    @Test
    void 有附件的技能才暴露受控脚本工具并传入本轮身份() throws Exception {
        String code = "skill_0123456789abcdef0123456789abcdef";
        skillDirectory = "{\"skills\":[{\"skillCode\":\"" + code + "\",\"name\":\"分析\",\"description\":\"分析\","
                + "\"whenToUse\":[],\"whenNotToUse\":[],\"hasAttachment\":true}]}";
        var runner = mock(SkillScriptRunner.class);
        when(runner.entries("user-token", code, 2)).thenReturn(List.of(new SkillScriptRunner.ScriptEntry("scripts/main.py", "python3")));
        when(runner.run("user-token", code, "scripts/main.py", List.of("hello world"), 2L, null)).thenReturn("完成");
        plane = new GatewayToolPlane(new GatewayClient("http://127.0.0.1:" + server.getAddress().getPort(),
                new ServiceCredential("agent-service", "test-secret"), Duration.ofSeconds(2), Duration.ofSeconds(5)), runner);
        assertThat(plane.catalogFor("user-token").find(GatewayToolPlane.SCRIPT_TOOL)).isPresent();
        var turn = plane.invokerFor("user-token");
        var execution = request(GatewayToolPlane.SCRIPT_TOOL, Map.of("skillCode", code, "script", "scripts/main.py", "args", List.of("hello world")));
        assertThat(Mono.from(turn.invoke(execution)).block(Duration.ofSeconds(5)).status()).isEqualTo(ToolInvocationStatus.DENIED);
        assertThat(Mono.from(turn.invoke(request(GatewayToolPlane.SKILL_DETAILS_TOOL, Map.of("skillCode", code)))).block(Duration.ofSeconds(5)).content())
                .contains("scripts/main.py", "python3");
        var result = Mono.from(turn.invoke(execution)).block(Duration.ofSeconds(5));
        assertThat(result.status()).isEqualTo(ToolInvocationStatus.OK);
        assertThat(result.content()).isEqualTo("完成");
        verify(runner).run("user-token", code, "scripts/main.py", List.of("hello world"), 2L, null);
    }

    @Test
    void 统一调用只发送编码和入参_对模型隐藏路由() {
        ToolInvocationResult result = invoke(GatewayToolPlane.CALL_TOOL,
                Map.of("endpointCode", "doctor.list", "args", Map.of("dept", "心内科")));
        assertThat(result.status()).isEqualTo(ToolInvocationStatus.OK);
        assertThat(result.content()).contains("doctor.list", "口径").doesNotContain("httpPath", "interface-doctor");
        assertThat(result.meta()).containsEntry("rowCount", 1).doesNotContainKey("httpPath");
        assertThat(calls).singleElement().asString().contains("doctor.list", "心内科")
                .doesNotContain("service", "httpMethod", "httpPath", "userId", "scope");
        invoke(GatewayToolPlane.CALL_TOOL,
                Map.of("endpointCode", "doctor.export.upload", "args", Map.of("session_id", "forged")));
        assertThat(calls.get(1)).contains("\"session_id\":\"s1\"").doesNotContain("forged");
    }

    @Test
    void 技能调用携带技能编码交网关校验() {
        invoke(GatewayToolPlane.CALL_TOOL, Map.of("endpointCode", "doctor.list", "args", Map.of(), "skillCode", "doctor_skill"));
        assertThat(calls).singleElement().asString().contains("\"skillCode\":\"doctor_skill\"");
    }

    @Test
    void 网关拒绝会保留拒绝结果_截断响应可正常处理() {
        callStatus = 403;
        assertThat(invoke(GatewayToolPlane.CALL_TOOL, Map.of("endpointCode", "doctor.upload", "args", Map.of())).status())
                .isEqualTo(ToolInvocationStatus.DENIED);
        callStatus = 200;
        response = "{\"truncated\":true,\"note\":\"响应过大\"}";
        ToolInvocationResult truncated = invoke(GatewayToolPlane.CALL_TOOL,
                Map.of("endpointCode", "doctor.list", "args", Map.of()));
        assertThat(truncated.meta()).containsEntry("truncated", true);
        assertThat(truncated.content()).contains("响应过大");
    }

    @Test
    void 旧只读工具不能绕回三元组入口() {
        assertThat(invoke("iface_doctor_list", Map.of()).status()).isEqualTo(ToolInvocationStatus.DENIED);
        assertThat(calls).isEmpty();
    }

    @Test
    void 非法网关响应不能伪装成成功() {
        response = "not json";
        assertThat(invoke(GatewayToolPlane.CALL_TOOL,
                Map.of("endpointCode", "doctor.list", "args", Map.of())).status()).isEqualTo(ToolInvocationStatus.ERROR);
    }

    private ToolInvocationResult invoke(String tool, Map<String, Object> args) {
        return Mono.from(plane.invokerFor("user-token").invoke(request(tool, args))).block(Duration.ofSeconds(5));
    }

    private static ToolInvocationRequest request(String tool, Map<String, Object> args) {
        return new ToolInvocationRequest(tool, args, "alice", "s1", "t1", "trace", "req", null, 0, Map.of());
    }

    private void record(HttpExchange exchange) throws IOException {
        assertThat(exchange.getRequestHeaders().getFirst(SignatureHeaders.API_KEY)).isEqualTo("agent-service");
        assertThat(exchange.getRequestHeaders().getFirst(SignatureHeaders.SIGNATURE)).startsWith("v1:");
        assertThat(exchange.getRequestHeaders().getFirst("Authorization")).isEqualTo("Bearer user-token");
        calls.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        exchange.getResponseBody().write(bytes);
        exchange.close();
    }
}
