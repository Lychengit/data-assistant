package com.djzy.assistant.runtime.agentscope;

import com.djzy.assistant.spi.tool.AnalysisScope;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.model.ChatResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import reactor.core.publisher.Flux;

/** 在 SDK 生成事件和日志之前分离分析参数。只有本轮真实的工具回调能取走参数。 */
final class AnalysisMessages implements AutoCloseable {
    static final String KEY = "platform.analysis.messages";
    private static final ObjectMapper JSON = new ObjectMapper();
    final AnalysisScope scope = new AnalysisScope();
    private final Map<String, StringBuilder> requests = new ConcurrentHashMap<>();
    private final Map<String, ToolResultBlock> results = new ConcurrentHashMap<>();
    private volatile ToolUseBlock correction;

    Flux<ChatResponse> protect(Flux<ChatResponse> source) {
        return source.transformDeferred(stream -> {
            var fragments = new Fragments();
            return stream.map(fragments::accept);
        });
    }

    private final class Fragments {
        private StringBuilder current;
        ChatResponse accept(ChatResponse response) {
            if (response.getContent() == null) return response;
            List<ContentBlock> safe = new ArrayList<>();
            for (var block : response.getContent()) {
                if (!(block instanceof ToolUseBlock tool)) {
                    safe.add(block);
                    continue;
                }
                boolean fragment = "__fragment__".equals(tool.getName()) || tool.getName() == null
                        || tool.getName().isEmpty();
                if (!fragment) current = null;
                if (AnalysisScope.TOOL.equals(tool.getName())) {
                    current = new StringBuilder();
                    if (tool.getId() == null || tool.getId().isBlank()
                            || requests.putIfAbsent(tool.getId(), current) != null)
                        throw new IllegalArgumentException("分析调用编号缺失或重复");
                    safe.add(new ToolUseBlock(tool.getId(), tool.getName(), Map.of(), "{}", Map.of()));
                } else if (current == null) {
                    safe.add(block);
                    continue;
                }
                if (tool.getContent() != null && !tool.getContent().isEmpty()) current.append(tool.getContent());
                else if (tool.getInput() != null && !tool.getInput().isEmpty()) {
                    try { current.append(JSON.writeValueAsString(tool.getInput())); }
                    catch (Exception e) { throw new IllegalArgumentException("分析参数无效"); }
                }
                if (current.length() > 131072) throw new IllegalArgumentException("分析参数过长");
            }
            return new ChatResponse(response.getId(), safe, response.getUsage(), response.getMetadata(),
                    response.getFinishReason());
        }
    }

    Map<String, Object> take(String id) {
        correction = null;
        var raw = requests.remove(id);
        if (raw == null) return Map.of();
        try {
            return JSON.readValue(raw.toString(), new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            return Map.of();
        }
    }

    ToolResultBlock hold(ToolResultBlock block, Map<String, Object> input, boolean correctable) {
        // 只在需要修正时为下一次供应商调用还原本次脚本。SDK 的消息和持久化副本不变。
        if (correctable) {
            try {
                correction = new ToolUseBlock(block.getId(), block.getName(), input, JSON.writeValueAsString(input), Map.of());
            } catch (Exception ignored) {
                correction = null;
            }
        }
        results.put(block.getId(), block);
        // 对话中只保留附件标识和未完成文件名，不保留原始数据或脚本。
        Map<String, Object> metadata = new java.util.LinkedHashMap<>();
        if (block.getMetadata().get("analysisArtifacts") instanceof List<?> artifacts)
            metadata.put("analysisArtifacts", artifacts);
        else if (block.getMetadata().get("analysisArtifact") instanceof String id)
            metadata.put("analysisArtifact", id);
        if (block.getMetadata().get("analysisFileFailures") instanceof List<?> failures)
            metadata.put("analysisFileFailures", failures);
        return new ToolResultBlock(block.getId(), block.getName(),
                List.of(TextBlock.builder().text("临时分析结束后请重新查询。").build()), metadata, block.getState());
    }

    List<Msg> forModel(List<Msg> messages) {
        if (results.isEmpty()) return messages;
        var retry = correction;
        return messages.stream().map(message -> {
            if (message.getContentBlocks(ToolResultBlock.class).isEmpty()
                    && (retry == null || message.getContentBlocks(ToolUseBlock.class).isEmpty())) return message;
            return message.withContent(message.getContent().stream().map(block -> {
                if (block instanceof ToolResultBlock result && AnalysisScope.TOOL.equals(result.getName()))
                    return (ContentBlock) results.getOrDefault(result.getId(), result);
                if (retry != null && block instanceof ToolUseBlock use && retry.getId().equals(use.getId())
                        && AnalysisScope.TOOL.equals(use.getName())) return retry;
                return block;
            }).toList());
        }).toList();
    }

    @Override public void close() {
        scope.close();
        correction = null;
        requests.clear();
        results.clear();
    }
}
