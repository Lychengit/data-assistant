package com.djzy.assistant.agentweb.gateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.djzy.assistant.agentstate.PlatformWorkspaceStore;
import com.djzy.assistant.runtime.agentscope.SandboxSettings;
import com.djzy.assistant.runtime.agentscope.SharedResultReader;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.middleware.ToolResultEvictionMiddleware;
import io.agentscope.harness.agent.tool.FilesystemTool;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import reactor.core.publisher.Flux;

/** 真 PG 验证框架自带转存和读取，不改变项目运行时配置。 */
@EnabledIfEnvironmentVariable(named = "DA_TEST_PG_URL", matches = ".+")
class AgentScopeEvictionPostgresTest {
    @Test void Docker中等大小输出可交给框架转存到共享工作区(@TempDir Path root) throws Exception {
        Process check = new ProcessBuilder("docker", "image", "inspect", "doctor-assistant/sandbox-python:3.12")
                .redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
        assumeTrue(check.waitFor() == 0, "缺少 Docker 镜像");
        var dataSource = new DriverManagerDataSource(System.getenv("DA_TEST_PG_URL"),
                System.getenv("DA_TEST_PG_USER"), System.getenv("DA_TEST_PG_PASSWORD"));
        var store = PlatformWorkspaceStore.create(dataSource);
        String agentName = "eviction-docker-test-" + UUID.randomUUID();
        var filesystem = new RemoteFilesystemSpec(store).isolationScope(IsolationScope.USER)
                .addSharedPrefix("large_tool_results/")
                .toFilesystem(root, agentName, IsolationScope.USER.toNamespaceFactory());
        var runtime = RuntimeContext.builder().userId("alice").sessionId("session-docker").build();
        var settings = new SandboxSettings(true, "doctor-assistant/sandbox-python:3.12", "/workspace", null, null, null, List.of("skills/"), null);
        var context = settings.toFilesystemSpec().toSandboxContext(root);
        var options = (DockerSandboxClientOptions) context.getClientOptions();
        String original;
        try (Sandbox sandbox = options.createClient().create(context.getWorkspaceSpec(), context.getSnapshotSpec(), options)) {
            sandbox.start();
            var output = sandbox.exec(runtime, "python3 -c 'print(chr(120)*100000+chr(90))'", 30);
            assertFalse(output.truncated());
            original = output.stdout();
            assertTrue(original.endsWith("Z\n"));
        }
        var result = new ToolResultBlock("docker-call", "sandbox_test", List.of(TextBlock.builder().text(original).build()));
        var input = new ReasoningInput(List.of(Msg.builderForRole(MsgRole.TOOL).name("sandbox_test").content(List.of(result)).build()), List.of(), null);
        var middleware = new ToolResultEvictionMiddleware(filesystem, ToolResultEvictionConfig.defaults());
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn(agentName);
        var sent = new AtomicReference<ReasoningInput>();
        middleware.onReasoning(agent, runtime, input, next -> { sent.set(next); return Flux.empty(); }).blockLast();
        var compact = sent.get().messages().getFirst().getContentBlocks(ToolResultBlock.class).getFirst();
        String placeholder = ((TextBlock) compact.getOutput().getFirst()).getText();
        var match = java.util.regex.Pattern.compile("`([^`]+)`").matcher(placeholder);
        assertTrue(match.find(), "没有转存路径");
        String path = match.group(1);
        try {
            assertEquals(original, filesystem.read(runtime, path, 0, 0).fileData().content());
            String singleLine = new FilesystemTool(filesystem).readFile(runtime, path, 0, 1).getOutput().stream()
                    .filter(io.agentscope.core.message.TextBlock.class::isInstance)
                    .map(io.agentscope.core.message.TextBlock.class::cast)
                    .map(io.agentscope.core.message.TextBlock::getText)
                    .collect(java.util.stream.Collectors.joining("\n"));
            // 2.1 原生 readFile 按 Unicode 字符分页。原文已由上面的直接读取逐字校验。
            assertTrue(singleLine.startsWith(original.substring(0, FilesystemTool.DEFAULT_READ_CHARS)));
            assertTrue(singleLine.contains("char_offset=" + FilesystemTool.DEFAULT_READ_CHARS));

            // 模型实际使用平台读取工具。首次省略行范围，续读必须覆盖同一范围，包含末尾换行。
            var reader = new SharedResultReader(filesystem);
            var restored = new StringBuilder();
            Integer cursor = null;
            do {
                String page = reader.readFile(runtime, path, null, null, cursor, null);
                int headerEnd = page.indexOf('\n');
                assertTrue(headerEnd > 0, "缺少续读位置");
                String header = page.substring(0, headerEnd);
                String position = header.substring(header.indexOf("next_char_offset=") + "next_char_offset=".length());
                restored.append(page.substring(headerEnd + 1));
                if ("null".equals(position)) break;
                int next = Integer.parseInt(position);
                assertTrue(next > (cursor == null ? 0 : cursor) && next <= original.length());
                cursor = next;
            } while (true);
            assertEquals(original, restored.toString());
        } finally {
            filesystem.delete(runtime, path);
        }
    }

    @Test void 框架转存保留原文并验证用户级共享(@TempDir Path root) {
        var dataSource = new DriverManagerDataSource(System.getenv("DA_TEST_PG_URL"),
                System.getenv("DA_TEST_PG_USER"), System.getenv("DA_TEST_PG_PASSWORD"));
        var store = PlatformWorkspaceStore.create(dataSource);
        String agentName = "eviction-test-" + UUID.randomUUID();
        var filesystem = new RemoteFilesystemSpec(store).isolationScope(IsolationScope.USER)
                .addSharedPrefix("large_tool_results/")
                .toFilesystem(root, agentName, IsolationScope.USER.toNamespaceFactory());
        var alice = RuntimeContext.builder().userId("alice").sessionId("session-a").build();
        var sameUserOtherSession = RuntimeContext.builder().userId("alice").sessionId("session-b").build();
        var bob = RuntimeContext.builder().userId("bob").sessionId("session-a").build();
        String original = "第一行\n" + "长文本".repeat(100) + "\n末尾标记";
        var toolResult = new ToolResultBlock("tool-call-1", "sample", List.of(TextBlock.builder().text(original).build()));
        var message = Msg.builderForRole(MsgRole.TOOL).name("sample").content(List.of(toolResult)).build();
        var input = new ReasoningInput(List.of(message), List.of(), null);
        var middleware = new ToolResultEvictionMiddleware(filesystem,
                ToolResultEvictionConfig.builder().maxResultChars(128).previewChars(16).build());
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn(agentName);
        var sent = new AtomicReference<ReasoningInput>();
        middleware.onReasoning(agent, alice, input, next -> { sent.set(next); return Flux.empty(); }).blockLast();
        var compact = sent.get().messages().getFirst().getContentBlocks(ToolResultBlock.class).getFirst();
        String placeholder = ((TextBlock) compact.getOutput().getFirst()).getText();
        var match = java.util.regex.Pattern.compile("`([^`]+)`").matcher(placeholder);
        assertTrue(match.find(), placeholder);
        String path = match.group(1);
        try {
            assertTrue(placeholder.contains("read_file"));
            assertEquals(original, filesystem.read(alice, path, 0, 0).fileData().content());
            assertEquals(original, filesystem.read(sameUserOtherSession, path, 0, 0).fileData().content());
            assertFalse(filesystem.read(bob, path, 0, 0).isSuccess());
            String firstLine = new FilesystemTool(filesystem).readFile(alice, path, 0, 1).getOutput().stream()
                    .filter(io.agentscope.core.message.TextBlock.class::isInstance)
                    .map(io.agentscope.core.message.TextBlock.class::cast)
                    .map(io.agentscope.core.message.TextBlock::getText)
                    .collect(java.util.stream.Collectors.joining("\n"));
            assertTrue(firstLine.contains("第一行"));
            assertFalse(firstLine.contains("末尾标记"));
            // 显式多行范围的下一页从换行之后继续，同一位置不能跨账号读取。
            var reader = new SharedResultReader(filesystem);
            assertTrue(reader.readFile(alice, path, 0, 2, null, 4).endsWith("next_char_offset=4\n第一行\n"));
            assertTrue(reader.readFile(sameUserOtherSession, path, 0, 2, 4, 3).endsWith("next_char_offset=7\n长文本"));
            assertTrue(reader.readFile(bob, path, 0, 2, 4, 3).startsWith("Error:"));
        } finally {
            filesystem.delete(alice, path);
        }
    }
}
