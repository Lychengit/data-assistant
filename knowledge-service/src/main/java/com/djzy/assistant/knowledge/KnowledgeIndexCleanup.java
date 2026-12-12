package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Common internal adapter operations; callers persist identifiers and step status. */
@Component
public class KnowledgeIndexCleanup {
    private final LightRagClient relation;
    private final PageIndexClient page;
    public KnowledgeIndexCleanup(LightRagClient relation, PageIndexClient page) { this.relation=relation; this.page=page; }

    static boolean hasRelation(Map<String,Object> doc) {
        Object status=doc.get("relation_status");
        return "indexed".equals(status) || "duplicate".equals(status);
    }

    static boolean hasPage(Map<String,Object> doc) {
        return doc.get("pageindex_id")!=null || "indexed".equals(doc.get("document_index_status"));
    }

    public void removeRelation(String library,UUID id) {
        var result=relation.deleteDocument(library,id);
        if(!"deleted".equals(result.path("status").asText())) throw new IllegalStateException("关系索引清理失败");
    }
    public String findPageId(String library,UUID id) {
        var result=page.findDocument(library,id);
        if(!result.has("indexId")) throw new IllegalStateException("文档索引查询失败");
        if(result.get("indexId").isNull()) return null;
        String pageId=result.get("indexId").asText();
        if(!pageId.matches("pi-[a-f0-9]{32}")) throw new IllegalStateException("文档索引标识无效");
        return pageId;
    }
    public void removePage(String library,UUID id,String pageId) {
        var result=page.deleteDocument(library,id,pageId);
        if(!"deleted".equals(result.path("status").asText())) throw new IllegalStateException("文档索引清理失败");
    }

    String observe(String step, String library, UUID id, Map<String,Object> doc) {
        return switch (step) {
            case "relation" -> relation.observeCleanup(library, id);
            case "document" -> doc.get("pageindex_id") instanceof String pageId
                    ? page.observeCleanup(library, id, pageId) : "unknown";
            default -> "unknown";
        };
    }
}
