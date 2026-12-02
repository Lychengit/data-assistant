package poc;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.permission.PermissionDecision;
import io.agentscope.core.tool.ToolBase;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.harness.agent.HarnessAgent;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class RealHitlTest {
    @TempDir Path workspace;

    @Test void 挂起后重建框架会话并确认_实际写工具执行一次() {
        assumeTrue(System.getenv("AGENTSCOPE_POC_JDBC_URL") != null, "需显式提供独立的 PoC 数据库");
        String ns = UUID.randomUUID().toString();
        AtomicInteger executed = new AtomicInteger();
        String pending;
        String turn;
        try (var agent = agent(ns, executed)) {
            var session = agent.session(context());
            var task = session.submit("task-1", "执行操作");
            turn = task.turnId();
            try {
                assertEquals("suspended", session.await(task).block(Duration.ofSeconds(30)).status(), session.executionError());
            } catch (IllegalStateException e) {
                throw new IllegalStateException("等待挂起超时: error=" + session.executionError() + ", state=" + session.inspect(), e);
            }
            assertEquals(0, executed.get());
            assertEquals(1, session.pending().size());
            pending = session.pending().keySet().iterator().next();
        }
        try (var agent = agent(ns, executed)) {
            var session = agent.session(context());
            assertTrue(session.pending().containsKey(pending));
            assertThrows(IllegalArgumentException.class, () -> session.respond("not-the-request", true));
            var result = session.respond(pending, true);
            assertEquals(turn, result.turnId());
            assertEquals("completed", session.await(result).block(Duration.ofSeconds(30)).status(), session.executionError());
            assertEquals(1, executed.get());
            assertTrue(session.pending().isEmpty());
        }
    }

    @Test void 两个实例同时确认同一真实工具调用() throws Exception {
        assumeTrue(System.getenv("AGENTSCOPE_POC_JDBC_URL") != null, "需显式提供独立的 PoC 数据库");
        String ns = UUID.randomUUID().toString();
        AtomicInteger executed = new AtomicInteger();
        String pending;
        try (var agent = agent(ns, executed)) {
            var session = agent.session(context());
            var task = session.submit("task-1", "执行操作");
            assertEquals("suspended", session.await(task).block(Duration.ofSeconds(30)).status(), session.executionError());
            pending = session.pending().keySet().iterator().next();
        }
        try (var a = agent(ns, executed); var b = agent(ns, executed);
                var executor = Executors.newFixedThreadPool(2)) {
            var first = a.session(context());
            var second = b.session(context());
            var start = new CountDownLatch(1);
            var f1 = executor.submit(() -> { start.await(); try { return first.respond(pending, true); } catch (IllegalArgumentException | IllegalStateException e) { return null; } });
            var f2 = executor.submit(() -> { start.await(); try { return second.respond(pending, true); } catch (IllegalArgumentException | IllegalStateException e) { return null; } });
            start.countDown();
            var t1 = f1.get();
            var t2 = f2.get();
            assertTrue(t1 != null || t2 != null, "至少一个确认请求应被接受");
            if (t1 != null) assertEquals("completed", first.await(t1).block(Duration.ofSeconds(30)).status(), first.executionError());
            if (t2 != null) assertEquals("completed", second.await(t2).block(Duration.ofSeconds(30)).status(), second.executionError());
            assertEquals(1, executed.get());
        }
    }

    private RuntimeContext context() {
        return RuntimeContext.builder().userId("u").sessionId("s").build();
    }

    private HarnessAgent agent(String ns, AtomicInteger executed) {
        var toolkit = new Toolkit();
        toolkit.registerTool(new ToolBase("write_action", "测试写操作", Map.of("type", "object"),
                false, true, false, null, false, false) {
            @Override public Mono<PermissionDecision> checkPermissions(Map<String, Object> input, PermissionContextState context) {
                return Mono.just(PermissionDecision.ask("确认操作"));
            }
            @Override public Mono<ToolResultBlock> callAsync(ToolCallParam param) {
                executed.incrementAndGet();
                return Mono.just(ToolResultBlock.text("done"));
            }
        });
        Model model = new Model() {
            @Override public String getModelName() { return "poc-model"; }
            @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                boolean result = messages.stream().anyMatch(m -> !m.getContentBlocks(ToolResultBlock.class).isEmpty());
                var content = result ? TextBlock.builder().text("done").build()
                        : ToolUseBlock.builder().id("write-1").name("write_action").input(Map.of()).build();
                return Flux.just(ChatResponse.builder().content(List.of(content)).build());
            }
        };
        return HarnessAgent.builder().name("poc-agent").agentId("poc-agent").workspace(workspace)
                .model(model).toolkit(toolkit).sessionLogStore((key, context) -> SharedStore.open(ns))
                .disableShellTool().disableFilesystemTools().disableWebTools().disableSubagents()
                .disableDynamicSubagents().disableDynamicSkills().disableDefaultWorkspaceSkills()
                .disableMemoryTools().disableMemoryHooks().disableToolsConfig().disableWorkspaceContext()
                .disableAtPathExpansion().build();
    }
}
