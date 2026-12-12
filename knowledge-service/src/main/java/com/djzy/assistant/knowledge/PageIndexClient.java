package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class PageIndexClient extends InternalModelClient {
    public PageIndexClient(ObjectMapper mapper,DataSource dataSource,
            @Value("${knowledge-service.llm-kek:}") String kek,
            @Value("${knowledge-service.pageindex-url}") String base,
            @Value("${knowledge-service.pageindex-secret:}") String secret) {
        super(mapper,dataSource,kek,base,secret,"PageIndex");
    }

    SearchResult search(String library, String query) {
        JsonNode response = invoke("/internal/search", Map.of("library", library, "query", query), Duration.ofMinutes(2));
        SearchPayload payload = SearchPayload.read(response);
        if (!payload.hasResults()) return new SearchResult(payload, null, false, List.of(), null);
        JsonNode observed = response.path("observedSources");
        boolean traceComplete = response.path("traceComplete").asBoolean(false) && observed.isArray();
        JsonNode judgment = response.path("judgment");
        String text = judgment.isTextual() && !judgment.asText().isBlank() ? judgment.asText() : null;
        JsonNode limited = response.path("excerptLimited");
        return new SearchResult(payload, text, traceComplete, SearchPayload.readElements(observed, JsonNode::asText),
                limited.isBoolean() ? limited.booleanValue() : null);
    }

    record SearchResult(SearchPayload payload, String judgment, boolean traceComplete, List<String> observedSources,
                        Boolean excerptLimited) {}

    public JsonNode findDocument(String library, UUID documentId) {
        return invokeWithoutModel("/internal/lookup", Map.of("library", library, "documentId", documentId.toString()),
                Duration.ofMinutes(2));
    }

    public JsonNode findCompletedDocument(String library, UUID documentId, String taskId, String preferredIndexId) {
        Map<String,Object> payload=new HashMap<>(Map.of("library",library,"documentId",documentId.toString(),"ifIdle",true));
        if(taskId!=null) payload.put("taskId",taskId);
        if(preferredIndexId!=null) payload.put("preferredIndexId",preferredIndexId);
        return invokeWithoutModel("/internal/lookup",payload,Duration.ofSeconds(4));
    }

    public JsonNode completedIndexes(String library,int offset) {
        return invokeWithoutModel("/internal/completed-indexes",Map.of("library",library,"offset",offset),
                Duration.ofSeconds(5));
    }

    public JsonNode deleteDocument(String library, UUID documentId, String indexId) {
        return invokeWithoutModel("/internal/delete", Map.of("library", library, "documentId", documentId.toString(), "indexId", indexId),
                Duration.ofMinutes(30));
    }

    public String observeCleanup(String library, UUID document, String indexId) {
        return invokeWithoutModel("/internal/cleanup-status", Map.of("library", library, "documentId", document.toString(),
                "indexId", indexId), Duration.ofSeconds(4)).path("status").asText();
    }

    public JsonNode deleteExtraIndex(String library,UUID documentId,String indexId,String keepIndexId) {
        Map<String,Object> payload=new HashMap<>(Map.of("library",library,"documentId",documentId.toString(),
                "indexId",indexId,"ifIdle",true));
        if(keepIndexId!=null) payload.put("keepIndexId",keepIndexId);
        return invokeWithoutModel("/internal/delete",payload,Duration.ofSeconds(15));
    }
}
