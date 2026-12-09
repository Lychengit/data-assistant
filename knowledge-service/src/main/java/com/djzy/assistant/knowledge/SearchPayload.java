package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** 两种检索适配服务共用的状态与原文片段。 */
record SearchPayload(boolean hasResults, List<Chunk> chunks) {
    static SearchPayload read(JsonNode response) {
        String status = response.path("status").asText();
        if ("no_results".equals(status)) return new SearchPayload(false, List.of());
        JsonNode chunks = response.path("chunks");
        if (!"success".equals(status) || !chunks.isArray()) throw new InvalidResponse();
        return new SearchPayload(true, readElements(chunks, Chunk::read));
    }

    static <T> List<T> readElements(JsonNode node, Function<JsonNode, T> read) {
        List<T> values = new ArrayList<>();
        for (JsonNode element : node) values.add(read.apply(element));
        return List.copyOf(values);
    }

    record Chunk(String source, String content, String chunkId, Integer page, String referenceId) {
        static Chunk read(JsonNode node) {
            JsonNode content = node.path("content");
            JsonNode number = node.path("page");
            Integer page = number.isIntegralNumber() && number.canConvertToInt() && number.asInt() > 0
                    ? number.asInt() : null;
            JsonNode reference = node.path("referenceId");
            return new Chunk(node.path("source").asText(), content.isTextual() ? content.asText() : "",
                    node.path("chunkId").asText(), page, reference.isTextual() ? reference.asText() : null);
        }
    }

    static final class InvalidResponse extends IllegalStateException {
        InvalidResponse() { super("检索结果无效"); }
    }
}
