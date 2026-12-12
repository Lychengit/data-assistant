package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeDeletion {
    private final KnowledgeDeletionMapper documents;
    private final KnowledgeTaskMapper tasks;

    public KnowledgeDeletion(KnowledgeDeletionMapper documents, KnowledgeTaskMapper tasks) {
        this.documents = documents;
        this.tasks = tasks;
    }

    @Transactional
    public void submitManual(String library, UUID id, boolean versionOnly, String userId) {
        if (!"active".equals(documents.lockLibrary(library)))
            throw new KnowledgeDocuments.Conflict("知识库当前不可删除单份资料");
        submit(library, id, versionOnly, userId);
    }

    @Transactional
    // 删除先登记待处理任务。已有索引操作或结果待确认时保留原文和索引状态。
    public void submit(String library, UUID id, boolean versionOnly, String userId) {
        if (library == null || library.isBlank() || id == null || userId == null || userId.isBlank() || userId.length() > 128)
            throw new IllegalArgumentException("缺少资料或操作者");
        String groupValue = documents.findGroup(library, id);
        if (groupValue == null) throw new IllegalArgumentException("资料不存在");
        UUID group = versionOnly ? null : UUID.fromString(groupValue);
        var targets = documents.lockTargets(library, id, group);
        if (targets.size() != documents.targetCount(library, id, group) || documents.hasConflicts(library, id, group))
            throw new KnowledgeDocuments.Conflict("资料正在处理或结果待确认，请稍后再试");
        if (targets.isEmpty()) return;
        if (versionOnly && "active".equals(documents.get(library, id).get("version_state")))
            throw new IllegalArgumentException("只能单独移除待切换或历史版本");
        if (documents.markTargetsDeleting(library, id, group) != targets.size())
            throw new KnowledgeDocuments.Conflict("资料状态已变化，请刷新后再试");
        for (String target : targets) {
            if (tasks.enqueue(UUID.fromString(target), KnowledgeTasks.DELETE_DOCUMENT, userId, "{}") != 1)
                throw new IllegalStateException("无法登记资料删除任务");
        }
    }
}
