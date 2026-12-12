package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class LightRagClient extends InternalModelClient {
    public LightRagClient(ObjectMapper mapper,DataSource dataSource,
            @Value("${knowledge-service.llm-kek:}") String kek,
            @Value("${knowledge-service.lightrag-url}") String base,
            @Value("${knowledge-service.lightrag-secret:}") String secret) {
        super(mapper,dataSource,kek,base,secret,"LightRAG");
    }

    SearchResult search(String library, String query) {
        JsonNode response = invoke("/internal/search", Map.of("library", library, "query", query), Duration.ofMinutes(2));
        SearchPayload payload = SearchPayload.read(response);
        // SDK 查询元数据保留原有对象结构，便于向调用方传递当前查询信息。
        JsonNode metadata = response.path("retrieval");
        JsonNode retrieval = metadata.isObject() ? metadata : null;
        if (!payload.hasResults()) return new SearchResult(payload, List.of(), List.of(), List.of(), retrieval);
        return new SearchResult(payload,
                SearchPayload.readElements(response.path("supportingChunks"), SearchPayload.Chunk::read),
                SearchPayload.readElements(response.path("entities"), Entity::read),
                SearchPayload.readElements(response.path("relations"), Relation::read), retrieval);
    }

    record SearchResult(SearchPayload payload, List<SearchPayload.Chunk> supportingChunks, List<Entity> entities,
                        List<Relation> relations, JsonNode retrieval) {}

    record Entity(String name, String type, String description, References references) {
        private static Entity read(JsonNode node) {
            return new Entity(node.path("name").asText(), node.path("entityType").asText(""),
                    node.path("description").asText(""), References.read(node));
        }
    }

    record Relation(String sourceEntity, String targetEntity, String description, String keywords,
                    Double weight, References references) {
        private static Relation read(JsonNode node) {
            JsonNode weight = node.path("weight");
            return new Relation(node.path("sourceEntity").asText(), node.path("targetEntity").asText(),
                    node.path("description").asText(""), node.path("keywords").asText(""),
                    weight.isNumber() ? weight.doubleValue() : null, References.read(node));
        }
    }

    record References(boolean complete, List<String> sources, List<String> evidenceChunkIds) {
        private static References read(JsonNode node) {
            JsonNode sources = node.path("sources");
            JsonNode evidenceIds = node.path("evidenceChunkIds");
            if (!node.path("sourcesComplete").asBoolean(false) || !sources.isArray()
                    || sources.isEmpty() || !evidenceIds.isArray()) return new References(false, List.of(), List.of());
            return new References(true, SearchPayload.readElements(sources, JsonNode::asText),
                    SearchPayload.readElements(evidenceIds, JsonNode::asText));
        }
    }

    /** SDK status is persisted state; processing alone does not prove a worker is alive. */
    public JsonNode documentStatus(String library, UUID documentId) {
        return invokeWithoutModel("/internal/status",Map.of("library",library,"documentId",documentId.toString()),Duration.ofSeconds(4));
    }

    public JsonNode recoverDocument(String library, UUID documentId) {
        return invoke("/internal/recover", Map.of("library", library, "documentId", documentId.toString()),
                Duration.ofMinutes(30));
    }

    static boolean isProcessed(JsonNode result) {
        return "found".equals(result.path("status").asText())
                && "processed".equals(result.path("documentStatus").asText());
    }

    static boolean isFailedAndCleaned(JsonNode result) {
        return "failed_cleaned".equals(result.path("status").asText());
    }

    public JsonNode deleteDocument(String library, UUID documentId) {
        return invokeWithModel("/internal/delete", Map.of("library", library, "documentId", documentId.toString()),
                Duration.ofMinutes(30), false);
    }

    public String observeCleanup(String library, UUID document) {
        return invokeWithoutModel("/internal/cleanup-status", Map.of("library", library, "documentId", document.toString()),
                Duration.ofSeconds(4)).path("status").asText();
    }
}
