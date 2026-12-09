package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class LightRagClient extends InternalModelClient {
    public LightRagClient(ObjectMapper mapper,JdbcTemplate jdbc,
            @Value("${knowledge-service.llm-kek:}") String kek,
            @Value("${knowledge-service.lightrag-url}") String base,
            @Value("${knowledge-service.lightrag-secret:}") String secret) {
        super(mapper,jdbc,kek,base,secret,"LightRAG");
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
}
