package com.djzy.assistant.runtime.agentscope;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.journal.InvocationRecorder;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.search.ToolSearchMode;
import io.agentscope.core.util.JsonUtils;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.ArrayList;
import java.util.List;
import reactor.core.publisher.Flux;

/** 仅修改发送给模型的摘要提示。无摘要时直接透传，原生日志及用户历史保持原样。 */
record SummarySourceModel(Model delegate, RuntimeContext context) implements Model {
    @Override
    public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        if (messages.stream().noneMatch(SummarySourceModel::summary)) {
            return delegate.stream(messages, tools, options);
        }
        var recorder = InvocationRecorder.from(context);
        if (recorder == null) return delegate.stream(messages, tools, options);
        // 同文摘要可能复用消息 ID，必须引用已提交的日志位置。调用模型前保存覆盖关系。
        recorder.captureState(context.getAgentState(), "summary_source");
        return recorder.flush().thenMany(Flux.defer(() -> {
            var annotated = new ArrayList<>(messages);
            for (int i = 0; i < messages.size(); i++) {
                var message = messages.get(i);
                if (summary(message)) annotated.set(i, annotate(message, recorder.durableSeq()));
            }
            return delegate.stream(annotated, tools, options);
        }));
    }

    private Msg annotate(Msg message, long seq) {
        var json = JsonUtils.getJsonCodec();
        var session = json.toJson(context.getSessionId());
        // SDK 内建工具支持 agentId/threadId，平台工具只接受已授权的会话及其日志位置。
        String nativeHint = "thread_history(agentId=" + json.toJson(AgentscopeRuntimeAdapter.AGENT_NAME)
                + ", sessionId=" + session + ", threadId=" + json.toJson(context.getThreadId()) + ")";
        String lookup = "thread_history(sessionId=" + session + ", seq=" + seq + ")";
        String content = message.getTextContent();
        String annotated = content.contains(nativeHint) ? content.replace(nativeHint, lookup)
                : content + "\n需要核对原话时使用平台工具 " + lookup + "。";
        return message.withContent(List.of(TextBlock.builder().text(annotated).build()));
    }

    private static boolean summary(Msg message) {
        return ConversationCompactor.SUMMARY_MSG_NAME.equals(message.getName());
    }

    // 上下文窗口、工具选择和调用观测仍由实际供应商实现决定。
    @Override public String getModelName() { return delegate.getModelName(); }
    @Override public boolean observesProviderAttempts() { return delegate.observesProviderAttempts(); }
    @Override public ToolSearchMode getToolSearchMode() { return delegate.getToolSearchMode(); }
    @Override public boolean supportsNativeStructuredOutput() { return delegate.supportsNativeStructuredOutput(); }
    @Override public boolean supportsNativeStructuredOutputWithTools() { return delegate.supportsNativeStructuredOutputWithTools(); }
    @Override public boolean supportsToolChoiceSpecific() { return delegate.supportsToolChoiceSpecific(); }
    @Override public int getContextWindowSize() { return delegate.getContextWindowSize(); }
}
