package com.djzy.assistant.knowledge;

import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeReprocess {
    private final KnowledgeReprocessMapper documents;
    private final KnowledgeDocumentMapper documentRows;
    private final KnowledgeTaskMapper tasks;
    private final KnowledgeLibraryLifecycle libraries;

    public KnowledgeReprocess(KnowledgeReprocessMapper documents, KnowledgeDocumentMapper documentRows, KnowledgeTaskMapper tasks,
            KnowledgeLibraryLifecycle libraries) {
        this.documents = documents;
        this.documentRows = documentRows;
        this.tasks = tasks;
        this.libraries = libraries;
    }

    @Transactional
    public void submit(String library, UUID id, String kind, String userId) {
        if (library == null || library.isBlank() || id == null || kind == null || !Set.of("full", "relation", "document").contains(kind)
                || userId == null || userId.isBlank() || userId.length() > 128)
            throw new IllegalArgumentException("重新处理参数无效");
        libraries.requireWritable(library);
        if (documentRows.lockDocument(library, id) == null) throw new IllegalArgumentException("资料不存在或不可操作");
        if (tasks.hasUnfinished(id)) throw busy();
        var doc = documents.get(library, id);
        if (doc == null) throw new IllegalArgumentException("资料不存在或不是当前版本");
        if ("idle".equals(doc.get("reprocess_state"))) {
            boolean full = "full".equals(kind);
            if (doc.get("content_format") == null || (!full && !Boolean.TRUE.equals(doc.get(
                    "relation".equals(kind) ? "relation_enabled" : "document_enabled"))))
                throw new IllegalArgumentException("该资料或知识库不支持所选处理方式");
            if (!full && "xmind".equals(doc.get("content_format")) && !"parsed".equals(doc.get("status")))
                throw new IllegalArgumentException("请先完成资料解析");
            if (documents.begin(library, id, kind) != 1) throw busy();
        } else if (documents.resume(library, id, kind) != 1) throw busy();
        if (tasks.enqueue(id, KnowledgeTasks.REPROCESS_DOCUMENT, userId, "{}") != 1)
            throw new IllegalStateException("无法登记资料重建任务");
    }

    private KnowledgeDocuments.Conflict busy() {
        return new KnowledgeDocuments.Conflict("资料正在处理或状态不允许重新处理，请稍后再试");
    }
}
