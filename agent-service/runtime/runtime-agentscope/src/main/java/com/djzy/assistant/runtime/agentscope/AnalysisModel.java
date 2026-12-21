package com.djzy.assistant.runtime.agentscope;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.search.ToolSearchMode;
import java.util.List;
import reactor.core.publisher.Flux;

/** 必须在 SDK RecordedModels 的内层。中间件收到的模型已经记录了原始分片和请求。 */
record AnalysisModel(Model delegate) implements Model {
    @Override public Flux<ChatResponse> stream(List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
        return Flux.deferContextual(ctx -> {
            AnalysisMessages analysis = ctx.get(AnalysisMessages.KEY);
            return analysis.protect(delegate.stream(analysis.forModel(messages), tools, options));
        });
    }

    @Override public String getModelName() { return delegate.getModelName(); }
    @Override public boolean observesProviderAttempts() { return delegate.observesProviderAttempts(); }
    @Override public ToolSearchMode getToolSearchMode() { return delegate.getToolSearchMode(); }
    @Override public boolean supportsNativeStructuredOutput() { return delegate.supportsNativeStructuredOutput(); }
    @Override public boolean supportsNativeStructuredOutputWithTools() { return delegate.supportsNativeStructuredOutputWithTools(); }
    @Override public boolean supportsToolChoiceSpecific() { return delegate.supportsToolChoiceSpecific(); }
    @Override public int getContextWindowSize() { return delegate.getContextWindowSize(); }
}
