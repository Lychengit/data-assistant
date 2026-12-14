package com.djzy.assistant.runtime.agentscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.spi.AgentEvent;
import com.djzy.assistant.spi.AgentEventType;
import com.djzy.assistant.spi.AgentRunRequest;
import com.djzy.assistant.spi.AgentSession;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.Snapshot;
import com.djzy.assistant.spi.tool.ToolCatalog;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agent.ThreadKey;
import io.agentscope.core.journal.InMemoryThreadJournalStore;
import io.agentscope.core.journal.ThreadHistory;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.InMemoryAgentStateStore;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/** 从 SDK 实际写出的原生日志还原问答。升级时验证历史接口和运行时使用相同的 ThreadKey。 */
class AgentStateContractTest {

    /** 固定回包：只说一句话，不调工具。 */
    private static final Model CANNED_MODEL = new Model() {
        @Override
        public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
            return Flux.just(ChatResponse.builder()
                    .id("resp-1")
                    .content(List.of(TextBlock.builder().text("上个月 1200 人次。").build()))
                    .finishReason("stop")
                    .build());
        }

        @Override
        public String getModelName() {
            return "canned";
        }
    };

    @Test
    void 跑完一轮后_从原生会话日志读回完整问答() {
        AgentStateStore stateStore = new InMemoryAgentStateStore();
        var journals = new InMemoryThreadJournalStore();
        AgentscopeRuntimeAdapter runtime = new AgentscopeRuntimeAdapter(
                request -> CANNED_MODEL, stateStore, Path.of("target", "contract-workspace"),
                null, SandboxSettings.disabled(), ConfirmRegistrar.NONE, journals);

        AgentRunRequest request = AgentRunRequest.builder()
                .userId("alice")
                .sessionId("s-contract")
                .requestId("t-1")
                .tools(ToolCatalog.empty())
                .toolInvoker(invocation -> null)
                .deadlineEpochMs(System.currentTimeMillis() + 30_000)
                .maxIters(3)
                .systemPromptPrefix("你是数据助手。")
                .build();
        AgentSession session = runtime.start(request);
        List<AgentEvent> events = new ArrayList<>();
        Flux.from(runtime.stream(session, new AgentTurn("t-1", "trace-1", "心内科门诊量", List.of(), Map.of())))
                .doOnNext(events::add)
                .blockLast();

        assertTrue(
                events.stream().anyMatch(event -> event.type() == AgentEventType.TURN_END),
                "模型有回包就该正常收尾，实际事件：" + events);

        var rc = RuntimeContext.builder().userId("alice").sessionId("s-contract").build();
        var key = new ThreadKey("alice", AgentscopeRuntimeAdapter.AGENT_NAME, "s-contract", rc.getThreadId());
        var messages = ThreadHistory.transcript(journals.open(key, rc)).messages();
        assertTrue(messages.stream().anyMatch(AgentStateContractTest::isUserQuestion), "缺少用户原话");
        assertTrue(messages.stream().anyMatch(message -> message.getRole() == MsgRole.ASSISTANT),
                "缺少助手答复");
        runtime.closeAll();
    }

    /** 用户提问 = 角色是 USER，且正文就是用户原话（第一块文本，不带平台附的快照）。 */
    private static boolean isUserQuestion(Msg message) {
        if (message.getRole() != MsgRole.USER) {
            return false;
        }
        List<io.agentscope.core.message.ContentBlock> blocks = message.getContent();
        if (blocks.isEmpty() || !(blocks.get(0) instanceof TextBlock first)) {
            return false;
        }
        return "心内科门诊量".equals(first.getText());
    }

    /** 快照（恢复）这条路也顺带钉一下：状态里存了东西，重建 agent 才能接着上下文聊。 */
    @Test
    void 快照导出运行时标识与版本() {
        AgentStateStore stateStore = new InMemoryAgentStateStore();
        AgentscopeRuntimeAdapter runtime = new AgentscopeRuntimeAdapter(
                request -> CANNED_MODEL, stateStore, Path.of("target", "contract-workspace"));
        AgentRunRequest request = AgentRunRequest.builder()
                .userId("alice")
                .sessionId("s-contract-2")
                .requestId("t-2")
                .tools(ToolCatalog.empty())
                .toolInvoker(invocation -> null)
                .deadlineEpochMs(System.currentTimeMillis() + 30_000)
                .maxIters(3)
                .build();

        Snapshot snapshot = runtime.snapshot(runtime.start(request));

        assertNotNull(snapshot);
        assertEquals(runtime.id(), snapshot.runtimeId());
        assertEquals(runtime.version(), snapshot.runtimeVersion());
    }
}
