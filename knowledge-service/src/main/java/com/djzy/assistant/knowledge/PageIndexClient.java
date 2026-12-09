package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class PageIndexClient extends InternalModelClient {
    public PageIndexClient(ObjectMapper mapper,JdbcTemplate jdbc,
            @Value("${knowledge-service.llm-kek:}") String kek,
            @Value("${knowledge-service.pageindex-url}") String base,
            @Value("${knowledge-service.pageindex-secret:}") String secret) {
        super(mapper,jdbc,kek,base,secret,"PageIndex");
    }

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

    public JsonNode deleteExtraIndex(String library,UUID documentId,String indexId,String keepIndexId) {
        Map<String,Object> payload=new HashMap<>(Map.of("library",library,"documentId",documentId.toString(),
                "indexId",indexId,"ifIdle",true));
        if(keepIndexId!=null) payload.put("keepIndexId",keepIndexId);
        return invokeWithoutModel("/internal/delete",payload,Duration.ofSeconds(15));
    }
}
