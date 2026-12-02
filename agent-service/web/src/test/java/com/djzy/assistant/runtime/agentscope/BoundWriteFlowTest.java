package com.djzy.assistant.runtime.agentscope;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.gateway.GatewayToolPlane;
import com.djzy.assistant.common.persistence.JdbcConfirmStore;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.spi.AgentEventType;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.ConfirmDecision;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.state.InMemoryAgentStateStore;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import reactor.core.publisher.Flux;

/** 运行时 → 平台工具 → 网关协议 → JDBC 凭据的集成；HTTP 网关为校验替身。 */
class BoundWriteFlowTest {
    @Test void 普通写操作可以经过确认(@TempDir Path workspace) throws Exception { runFlow(workspace, false, false); }
    @Test void 文件上传可以经过确认(@TempDir Path workspace) throws Exception { runFlow(workspace, true, false); }
    @Test void 同一工具读取接口无需确认(@TempDir Path workspace) throws Exception { runFlow(workspace, false, true); }

    private void runFlow(Path workspace, boolean file, boolean read) throws Exception {
        var ds = new JdbcDataSource();
        ds.setURL("jdbc:h2:mem:bound-flow-" + java.util.UUID.randomUUID() + ";MODE=PostgreSQL;DB_CLOSE_DELAY=-1");
        new JdbcTemplate(ds).execute("CREATE TABLE pending_confirm (confirm_id VARCHAR(64) PRIMARY KEY, session_id VARCHAR(64), turn_id VARCHAR(64), user_id VARCHAR(64), action VARCHAR(128), summary VARCHAR(1000), status VARCHAR(16), expires_at TIMESTAMP, resolved_at TIMESTAMP)");
        var store = new JdbcConfirmStore(ds);
        var mapper = new ObjectMapper();
        var executed = new AtomicInteger();
        var toolOutput = new java.util.concurrent.atomic.AtomicReference<String>();
        String version = "a".repeat(64);
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(GatewayToolPlane.SKILLS_PATH, x -> respond(x, 200, "{\"skills\":[]}"));
        server.createContext(GatewayToolPlane.CATALOG_PATH, x -> respond(x, 200,
                "{\"skills\":[],\"endpoints\":[{\"endpointCode\":\"demo.write\",\"name\":\"修改\",\"summary\":\"修改数据\",\"write\":true},{\"endpointCode\":\"demo.read\",\"name\":\"查询\",\"summary\":\"查询数据\",\"write\":false}]}"));
        server.createContext(GatewayToolPlane.ENDPOINT_CALL_PATH, x -> {
            @SuppressWarnings("unchecked")
            Map<String, Object> body = mapper.readValue(x.getRequestBody(), Map.class);
            assertEquals(read ? "demo.read" : "demo.write", body.get("endpointCode"));
            if (read) assertNull(body.get("confirmId"));
            if (file) assertEquals("YWJj", ((Map<?, ?>) body.get("args")).get("content_base64"));
            boolean ok = read || store.consumeForEndpoint((String) body.get("confirmId"), "u", (String) body.get("sessionId"), "demo.write");
            if (ok) executed.incrementAndGet();
            respond(x, ok ? 200 : 403, ok ? "{\"rows\":[]}" : "{\"error\":\"denied\"}");
        });
        server.start();
        try {
            var plane = new GatewayToolPlane(new GatewayClient("http://127.0.0.1:" + server.getAddress().getPort(),
                    new ServiceCredential("agent-service", "secret"), Duration.ofSeconds(2), Duration.ofSeconds(5)));
            Model model = new Model() {
                @Override public String getModelName() { return "test-model"; }
                @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                    boolean done = messages.stream().anyMatch(message -> message.getRole() == MsgRole.TOOL);
                    if (done) toolOutput.set(messages.stream().filter(message -> message.getRole() == MsgRole.TOOL)
                            .flatMap(message -> message.getContentBlocks(io.agentscope.core.message.ToolResultBlock.class).stream())
                            .flatMap(block -> block.getOutput().stream()).map(Object::toString).toList().toString());
                    Map<String, Object> input = Map.of("endpointCode", read ? "demo.read" : "demo.write", "args", file ? Map.of("q", "1", "content_base64", "YWJj") : Map.of("q", "1"));
                    String content;
                    try { content = mapper.writeValueAsString(input); }
                    catch (com.fasterxml.jackson.core.JsonProcessingException e) { throw new IllegalStateException(e); }
                    return Flux.just(ChatResponse.builder().id("r").content(done
                            ? List.of(TextBlock.builder().text("完成").build())
                            : List.of(new ToolUseBlock("call", "call_interface", input, content, Map.of()))).finishReason("stop").build());
                }
            };
            ConfirmRegistrar registrar = (user, session, turn, summary, endpoint) -> store.register(user, session, turn, endpoint, summary, null);
            var runtime = new AgentscopeRuntimeAdapter(req -> model, new InMemoryAgentStateStore(), workspace, null, null, null, registrar);
            var req = AgentRunRequest.builder().userId("u").sessionId("s").requestId("req")
                    .tools(plane.catalogFor("token")).toolInvoker(plane.invokerFor("token"))
                    .deadlineEpochMs(System.currentTimeMillis() + 30000).maxIters(3).build();
            var session = runtime.start(req);
            var first = Flux.from(runtime.stream(session, new AgentTurn("t1", "trace", "修改", List.of(), Map.of()))).collectList().block();
            if (read) {
                assertTrue(first.stream().noneMatch(e -> e.type() == AgentEventType.AWAITING_CONFIRM));
                assertEquals(1, executed.get());
                return;
            }
            var prompt = first.stream().filter(e -> e.type() == AgentEventType.AWAITING_CONFIRM).findFirst().orElseThrow();
            assertTrue(String.valueOf(prompt.payload().get("summary")).contains("\"q\":\"1\""));
            assertFalse(String.valueOf(prompt.payload().get("summary")).contains("YWJj"));
            assertEquals(0, executed.get());
            runtime.confirm(session, ConfirmDecision.approve(String.valueOf(prompt.payload().get("confirmId")), ""));
            var second = Flux.from(runtime.stream(session, new AgentTurn("t2", "trace", "", List.of(), Map.of()))).collectList().block();
            assertEquals(1, executed.get(), () -> "tool=" + toolOutput.get() + ", events=" + second);
        } finally {
            server.stop(0);
        }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange x, int code, String body) throws java.io.IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.sendResponseHeaders(code, bytes.length);
        x.getResponseBody().write(bytes);
        x.close();
    }
}
