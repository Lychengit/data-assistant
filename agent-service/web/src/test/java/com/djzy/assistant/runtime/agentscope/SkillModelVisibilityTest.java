package com.djzy.assistant.runtime.agentscope;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.gateway.GatewayToolPlane;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.AgentTurn;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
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
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;

/** 用替身模型检查当前代码传给模型的工具清单，不评价真实模型的选择能力。 */
class SkillModelVisibilityTest {
    @Test void 已授权技能摘要通过工具定义发给模型而正文按需读取(@TempDir Path workspace) throws Exception {
        String a = "skill_aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", b = "skill_bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(GatewayToolPlane.SKILLS_PATH, x -> respond(x, "{\"skills\":["
                + "{\"skillCode\":\"" + a + "\",\"name\":\"名单查询\",\"description\":\"人员科室\",\"whenToUse\":[\"姓名\"],\"whenNotToUse\":[\"工作量\"]},"
                + "{\"skillCode\":\"" + b + "\",\"name\":\"工作量分析\",\"description\":\"月度门诊量\",\"whenToUse\":[\"门诊量\"],\"whenNotToUse\":[\"名单\"]}]}"));
        server.createContext(GatewayToolPlane.CATALOG_PATH, x -> respond(x, "{\"skills\":[],\"endpoints\":["
                + "{\"endpointCode\":\"doctor.list\",\"name\":\"名单\",\"summary\":\"人员\",\"write\":false}],\"skillEndpoints\":{}}"));
        server.start();
        try {
            var plane = new GatewayToolPlane(new GatewayClient("http://127.0.0.1:" + server.getAddress().getPort(),
                    new ServiceCredential("agent-service", "test-secret"), Duration.ofSeconds(2), Duration.ofSeconds(5)));
            var captured = new AtomicReference<List<ToolSchema>>();
            Model model = new Model() {
                @Override public String getModelName() { return "capture-tools"; }
                @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                    captured.set(List.copyOf(tools));
                    return Flux.just(ChatResponse.builder().id("reply").content(List.of(TextBlock.builder().text("完成").build())).finishReason("stop").build());
                }
            };
            var runtime = new AgentscopeRuntimeAdapter(req -> model, new InMemoryAgentStateStore(), workspace);
            var request = AgentRunRequest.builder().userId("u").sessionId("s").requestId("r")
                    .tools(plane.catalogFor("token")).toolInvoker(plane.invokerFor("token"))
                    .deadlineEpochMs(System.currentTimeMillis() + 30000).maxIters(3).build();
            var session = runtime.start(request);
            runtime.stream(session, new AgentTurn("t", "trace", "查询", List.of(), Map.of())).blockLast();
            var skill = captured.get().stream().filter(t -> t.getName().equals(GatewayToolPlane.SKILL_DETAILS_TOOL)).findFirst().orElseThrow();
            assertTrue(skill.getDescription().contains("名单查询") && skill.getDescription().contains("工作量分析"));
            assertTrue(skill.getDescription().contains("姓名") && skill.getDescription().contains("门诊量"));
            assertTrue(skill.getParameters().toString().contains(a) && skill.getParameters().toString().contains(b));
            assertFalse(skill.getDescription().contains("结果状态：待复核"));
        } finally { server.stop(0); }
    }

    private static void respond(com.sun.net.httpserver.HttpExchange exchange, String json) throws java.io.IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }
}
