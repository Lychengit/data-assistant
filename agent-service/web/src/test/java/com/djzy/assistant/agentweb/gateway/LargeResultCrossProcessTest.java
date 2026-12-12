package com.djzy.assistant.agentweb.gateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.djzy.assistant.agentstate.PlatformAgentStateStore;
import com.djzy.assistant.agentstate.PlatformWorkspaceStore;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner;
import com.djzy.assistant.runtime.agentscope.AgentscopeRuntimeAdapter;
import com.djzy.assistant.runtime.agentscope.SandboxSettings;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.tool.ToolCatalog;
import com.djzy.assistant.spi.tool.ToolCategory;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolSpec;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.*;
import io.agentscope.core.model.*;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.spec.RemoteFilesystemSpec;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import reactor.core.publisher.Flux;

/** 两个独立 JVM + 真实 PG 和 Docker；模型与附件来源为测试替身。 */
@EnabledIfEnvironmentVariable(named = "DA_TEST_PG_URL", matches = ".+")
class LargeResultCrossProcessTest {
    private static final String AGENT = "doctor-data-assistant";
    private static final String IMAGE = "doctor-assistant/sandbox-python:3.12";

    @Test void 脚本结果跨进程转存读取及用户隔离(@TempDir Path temp) throws Exception {
        scenario(temp, false);
    }

    @Test void Agent启用沙箱时脚本结果跨进程转存读取(@TempDir Path temp) throws Exception {
        scenario(temp, true);
    }

    private void scenario(Path temp, boolean sandboxEnabled) throws Exception {
        assumeTrue(new ProcessBuilder("docker", "image", "inspect", IMAGE).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectErrorStream(true).start().waitFor() == 0, "缺少 Docker 镜像");
        String user = "eviction-it-" + UUID.randomUUID();
        Path handoff = temp.resolve("path.txt");
        var ds = dataSource();
        var state = PlatformAgentStateStore.create(ds);
        var store = PlatformWorkspaceStore.create(ds);
        try {
            child("write", user, handoff, temp, sandboxEnabled);
            child("read", user, handoff, temp, sandboxEnabled);
        } finally {
            if (Files.exists(handoff)) {
                var fs = new RemoteFilesystemSpec(store).isolationScope(IsolationScope.USER).addSharedPrefix("large_tool_results/")
                        .toFilesystem(temp, AGENT, IsolationScope.USER.toNamespaceFactory());
                fs.delete(RuntimeContext.builder().userId(user).sessionId("write").build(), Files.readString(handoff));
            }
            state.delete(user, "write");
            state.delete(user, "read");
            state.delete(user + "-other", "read");
        }
    }

    private static void child(String mode, String user, Path handoff, Path temp, boolean sandboxEnabled) throws Exception {
        String cp = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
        Path log = temp.resolve(mode + ".log");
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Dstdout.encoding=UTF-8", "-Dstderr.encoding=UTF-8", "-cp", cp, LargeResultCrossProcessTest.class.getName(), mode, user, handoff.toString(), temp.toString(),
                Boolean.toString(sandboxEnabled))
                .redirectErrorStream(true).redirectOutput(log.toFile()).start();
        if (!p.waitFor(90, TimeUnit.SECONDS)) { p.destroyForcibly(); fail("子进程超时：" + mode); }
        assertEquals(0, p.exitValue(), () -> "子进程失败：" + mode + "\n" + readLog(log));
    }

    public static void main(String[] args) throws Exception {
        String mode = args[0], user = args[1];
        Path handoff = Path.of(args[2]), workspace = Path.of(args[3]).resolve(mode);
        var ds = dataSource();
        var state = PlatformAgentStateStore.create(ds);
        var shared = PlatformWorkspaceStore.create(ds);
        var sandbox = Boolean.parseBoolean(args[4])
                ? new SandboxSettings(true, IMAGE, "/workspace", null, null, null,
                        List.of("skills/", "large_tool_results/"), null)
                : SandboxSettings.disabled();
        if (mode.equals("write")) {
            var reader = mock(SkillAttachmentReader.class);
            when(reader.read("token", "long_skill")).thenReturn(new SkillAttachmentReader.Attachment(1, "long.py",
                    "print('FIRST_LINE')\nprint('x' * 81000 + '😀終')\nprint('LAST_LINE')\n".getBytes(StandardCharsets.UTF_8)));
            var runner = new SkillScriptRunner(reader, IMAGE);
            var model = new ScenarioModel(null);
            var runtime = new AgentscopeRuntimeAdapter(request -> model, state, workspace, shared, sandbox);
            var catalog = ToolCatalog.of(List.of(ToolSpec.read("run_script", "运行技能脚本", Map.of("type", "object"), ToolCategory.SKILL)));
            var request = request(user, "write", catalog, invocation -> {
                try { return Flux.just(ToolInvocationResult.ok(runner.run("token", "long_skill", "long.py", List.of()), Map.of())); }
                catch (Exception e) { return Flux.error(e); }
            });
            runtime.stream(runtime.start(request), turn()).blockLast();
            if (model.path == null) throw new IllegalStateException("模型没有收到转存路径");
            Files.writeString(handoff, model.path);
        } else {
            String path = Files.readString(handoff);
            var fs = new RemoteFilesystemSpec(shared).isolationScope(IsolationScope.USER).addSharedPrefix("large_tool_results/")
                    .toFilesystem(workspace, AGENT, IsolationScope.USER.toNamespaceFactory());
            var stored = fs.read(RuntimeContext.builder().userId(user).sessionId("read").build(), path, 0, 0);
            if (!stored.isSuccess() || stored.fileData() == null
                    || !stored.fileData().content().contains("x".repeat(81000))
                    || !stored.fileData().content().contains("LAST_LINE")) {
                throw new IllegalStateException("第二进程未读到完整转存结果");
            }
            var model = new ScenarioModel(path);
            var runtime = new AgentscopeRuntimeAdapter(request -> model, state, workspace, shared, sandbox);
            runtime.stream(runtime.start(request(user, "read", ToolCatalog.empty(), invocation -> Flux.empty())), turn()).blockLast();
            if (model.readOutput == null || !model.readOutput.contains("FIRST_LINE")) throw new IllegalStateException("同用户未读到原文: " + model.readOutput);
            // 框架把返回的字符串序列化为 JSON，给模型的文本里换行表现为转义序列。
            if (!model.readOutput.contains("next_char_offset=81001\\n😀") || model.readOutput.contains("終"))
                throw new IllegalStateException("同用户未读到单行分段: " + model.readOutput);
            var otherModel = new ScenarioModel(path);
            var other = new AgentscopeRuntimeAdapter(request -> otherModel, state, workspace, shared, sandbox);
            other.stream(other.start(request(user + "-other", "read", ToolCatalog.empty(), invocation -> Flux.empty())), turn()).blockLast();
            if (otherModel.readOutput == null || !otherModel.readOutput.contains("Error:")
                    || otherModel.readOutput.contains("FIRST_LINE") || otherModel.readOutput.contains("😀"))
                throw new IllegalStateException("其他用户读取结果异常");
        }
    }

    private static AgentTurn turn() { return new AgentTurn("turn", "trace", "处理结果", List.of(), Map.of()); }
    private static AgentRunRequest request(String user, String session, ToolCatalog tools, com.djzy.assistant.spi.tool.ToolInvoker invoker) {
        return AgentRunRequest.builder().userId(user).sessionId(session).requestId("test").tools(tools).toolInvoker(invoker)
                .deadlineEpochMs(System.currentTimeMillis() + 60000).maxIters(4).build();
    }
    private static DriverManagerDataSource dataSource() {
        return new DriverManagerDataSource(System.getenv("DA_TEST_PG_URL"), System.getenv("DA_TEST_PG_USER"), System.getenv("DA_TEST_PG_PASSWORD"));
    }
    private static String readLog(Path file) { try { return new String(Files.readAllBytes(file), StandardCharsets.UTF_8); } catch (Exception e) { return e.toString(); } }

    private static final class ScenarioModel implements Model {
        final String readPath;
        int count;
        String path;
        String readOutput;
        ScenarioModel(String readPath) { this.readPath = readPath; }
        @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
            count++;
            if (count == 1 && readPath == null) return reply(new ToolUseBlock("execute", "run_script", Map.of()));
            if (count == 1) {
                String json = "{\"path\":\"" + readPath + "\",\"offset\":0,\"limit\":1}";
                return reply(new ToolUseBlock("read", "read_file", Map.of("path", readPath, "offset", 0, "limit", 1), json, null));
            }
            if (count == 2 && readPath != null) {
                var input = Map.<String, Object>of("path", readPath, "offset", 1, "char_offset", 81000, "char_limit", 1);
                String json = "{\"path\":\"" + readPath + "\",\"offset\":1,\"char_offset\":81000,\"char_limit\":1}";
                return reply(new ToolUseBlock("read-chunk", "read_file", input, json, null));
            }
            StringBuilder all = new StringBuilder();
            for (Msg message : messages) for (ToolResultBlock block : message.getContentBlocks(ToolResultBlock.class))
                for (ContentBlock value : block.getOutput()) if (value instanceof TextBlock t) all.append(t.getText());
            if (readPath == null) {
                var match = Pattern.compile("`(large_tool_results/[^`]+)`").matcher(all);
                if (match.find()) path = match.group(1);
            } else readOutput = all.toString();
            return reply(TextBlock.builder().text("done").build());
        }
        @Override public String getModelName() { return "cross-process-test"; }
        private static Flux<ChatResponse> reply(ContentBlock content) {
            return Flux.just(ChatResponse.builder().id("test").content(List.of(content)).finishReason("stop").build());
        }
    }
}
