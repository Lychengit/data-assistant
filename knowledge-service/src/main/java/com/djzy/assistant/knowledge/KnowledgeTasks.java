package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short transactions for task ownership; external work never runs inside these methods. */
@Service
public class KnowledgeTasks {
    private final KnowledgeTaskMapper tasks;
    private final KnowledgeVersioning versions;
    public KnowledgeTasks(KnowledgeTaskMapper tasks, KnowledgeVersioning versions) { this.tasks=tasks; this.versions=versions; }

    public record Claimed(long id, UUID documentId, String kind, String detail, UUID executionId) {}
    public record Uncertain(long id, UUID documentId, String kind, String detail, UUID reconciliationId) {}

    /** Register a pending document index, serialized with operations on the same document. */
    @Transactional
    public void enqueuePendingDocumentIndex() {
        Map<String,Object> doc=tasks.pendingDocumentIndex();
        if(doc!=null && tasks.enqueue((UUID)doc.get("id"),"document_index",null,"{}")!=1)
            throw new IllegalStateException("无法创建文档索引任务");
    }

    @Transactional
    public void enqueuePendingRelationIndex() {
        Map<String,Object> doc=tasks.pendingRelationIndex();
        if(doc!=null && tasks.enqueue((UUID)doc.get("id"),"relation_index",null,"{}")!=1)
            throw new IllegalStateException("无法创建关系索引任务");
    }

    /** Reject conflicting user operations; the document row also serializes concurrent claims. */
    @Transactional
    public boolean requestOperation(String library, UUID documentId, String kind, String requestedBy, String detail) {
        if(library==null || library.isBlank() || documentId==null || kind==null || !kind.matches("[a-z][a-z0-9_.-]{0,63}")
                || detail==null || (requestedBy!=null && requestedBy.length()>128))
            throw new IllegalArgumentException("缺少资料或任务信息");
        if(tasks.lockDocument(library,documentId)==null) throw new IllegalArgumentException("资料不存在或不可操作");
        if(tasks.hasUnfinished(documentId)) return false;
        if(tasks.enqueue(documentId,kind,requestedBy,detail)!=1) throw new IllegalStateException("无法创建资料处理任务");
        return true;
    }

    @Transactional
    public Claimed claim(String kind, String workerId) {
        if (kind==null || kind.isBlank() || workerId==null || workerId.isBlank() || workerId.length()>128)
            throw new IllegalArgumentException("缺少任务类型或执行者");
        Map<String,Object> row=tasks.next(kind);
        if(row==null) return null;
        long id=((Number)row.get("id")).longValue();
        UUID executionId=UUID.randomUUID();
        if(tasks.claim(id,executionId,workerId)!=1) throw new IllegalStateException("任务领取状态已变化");
        return new Claimed(id,(UUID)row.get("document_id"),(String)row.get("kind"),(String)row.get("detail"),executionId);
    }

    @Transactional
    public UUID markReconcile(long id, UUID executionId, String reason) {
        UUID reconciliationId=UUID.randomUUID();
        return tasks.reconcile(id,executionId,reconciliationId,reason)==1 ? reconciliationId : null;
    }

    @Transactional
    public boolean heartbeat(long id, UUID executionId) {
        return tasks.heartbeat(id,executionId)==1;
    }

    @Transactional
    public boolean setParseTarget(long id, UUID executionId, String storageKey) {
        if(storageKey==null || storageKey.isBlank()) throw new IllegalArgumentException("缺少解析产物路径");
        return tasks.setParseTarget(id,executionId,storageKey)==1;
    }

    /** Expiration only marks an unknown outcome; database time avoids node clock skew. */
    @Transactional
    public Uncertain markStaleAfter(long seconds) {
        if(seconds<1) throw new IllegalArgumentException("失联时间无效");
        return markStaleRow(tasks.staleByAge(seconds));
    }

    private Uncertain markStaleRow(Map<String,Object> row) {
        if(row==null) return null;
        long id=((Number)row.get("id")).longValue();
        UUID reconciliationId=UUID.randomUUID();
        if(tasks.reconcile(id,(UUID)row.get("execution_id"),reconciliationId,"执行状态待核实")!=1)
            throw new IllegalStateException("任务状态已变化");
        return new Uncertain(id,(UUID)row.get("document_id"),(String)row.get("kind"),(String)row.get("detail"),reconciliationId);
    }

    @Transactional
    public boolean finish(long id, UUID executionId, String state, String reason) {
        if(!"failed".equals(state) && !"cancelled".equals(state))
            throw new IllegalArgumentException("无效的任务终态");
        return tasks.finish(id,executionId,state,reason)==1;
    }

    /** Call only after the external operation's actual outcome has been verified. */
    @Transactional
    public boolean resolve(long id, UUID reconciliationId, String state, String reason) {
        if(!"failed".equals(state) && !"cancelled".equals(state))
            throw new IllegalArgumentException("无效的任务终态");
        return tasks.resolve(id,reconciliationId,state,reason)==1;
    }

    /** The caller must first verify that the previous external operation has stopped. */
    @Transactional
    public boolean retryAfterConfirmation(long id, UUID reconciliationId) {
        return tasks.retry(id,reconciliationId)==1;
    }

    /** The previous attempt had not registered an object key and can no longer do so. */
    @Transactional
    public boolean retryParseWithoutTarget(long id, UUID reconciliationId) {
        return tasks.retryParseWithoutTarget(id,reconciliationId)==1;
    }

    @Transactional
    public boolean completeParse(long id, UUID executionId, String storageKey) {
        if(storageKey==null || storageKey.isBlank()) throw new IllegalArgumentException("缺少解析产物");
        return complete(id,executionId,"running","parse",row -> tasks.saveParse((UUID)row.get("document_id"),storageKey));
    }

    @Transactional
    public boolean failParse(long id, UUID executionId, String reason) {
        Map<String,Object> row=tasks.lockOwned(id,executionId,"running");
        if(row==null) return false;
        if(!"parse".equals(row.get("kind"))) throw new IllegalArgumentException("任务类型与结果不匹配");
        if(tasks.failParse((UUID)row.get("document_id"),reason)!=1 || tasks.finish(id,executionId,"failed",reason)!=1)
            throw new IllegalStateException("无法记录解析失败");
        return true;
    }

    @Transactional
    public boolean completeRelation(long id, UUID executionId, String status) {
        if(!"indexed".equals(status) && !"duplicate".equals(status)) throw new IllegalArgumentException("无效的索引结果");
        return complete(id,executionId,"running","relation_index",row -> tasks.saveRelation((UUID)row.get("document_id"),status));
    }

    @Transactional
    public boolean failRelationBeforeCall(long id, UUID executionId, String reason) {
        return failIndex(id, executionId, "relation_index", reason, tasks::failRelation);
    }

    @Transactional
    public boolean failDocumentIndex(long id, UUID executionId, String reason) {
        return failIndex(id, executionId, "document_index", reason, tasks::failDocumentIndex);
    }

    private boolean failIndex(long id, UUID executionId, String kind, String reason,
            java.util.function.ToIntBiFunction<UUID, String> updateDocument) {
        Map<String,Object> row=tasks.lockOwned(id,executionId,"running");
        if(row==null) return false;
        if(!kind.equals(row.get("kind"))) throw new IllegalArgumentException("任务类型与结果不匹配");
        if(updateDocument.applyAsInt((UUID)row.get("document_id"),reason)!=1 || tasks.finish(id,executionId,"failed",reason)!=1)
            throw new IllegalStateException("无法记录索引失败");
        return true;
    }

    @Transactional
    public boolean completeDocumentIndex(long id, UUID executionId, String indexId) {
        if(indexId==null || !indexId.matches("pi-[a-f0-9]{32}")) throw new IllegalArgumentException("无效的文档索引标识");
        return complete(id,executionId,"running","document_index",row -> tasks.saveDocumentIndex((UUID)row.get("document_id"),indexId));
    }

    /** The caller must verify the external result before resolving an uncertain task. */
    @Transactional
    public boolean confirmRelation(long id, UUID reconciliationId, String status) {
        if(!"indexed".equals(status) && !"duplicate".equals(status)) throw new IllegalArgumentException("无效的索引结果");
        return complete(id,reconciliationId,"reconcile","relation_index",row -> tasks.saveRelation((UUID)row.get("document_id"),status));
    }

    @Transactional
    public boolean confirmDocumentIndex(long id, UUID reconciliationId, String indexId) {
        if(indexId==null || !indexId.matches("pi-[a-f0-9]{32}")) throw new IllegalArgumentException("无效的文档索引标识");
        return complete(id,reconciliationId,"reconcile","document_index",row -> tasks.saveDocumentIndex((UUID)row.get("document_id"),indexId));
    }

    @Transactional
    public boolean confirmParse(long id, UUID reconciliationId, String storageKey) {
        if(storageKey==null || storageKey.isBlank()) throw new IllegalArgumentException("缺少解析产物");
        return complete(id,reconciliationId,"reconcile","parse",row -> tasks.saveParse((UUID)row.get("document_id"),storageKey));
    }

    private boolean complete(long id, UUID executionId, String state, String kind, java.util.function.ToIntFunction<Map<String,Object>> save) {
        Map<String,Object> row=tasks.lockOwned(id,executionId,state);
        if(row==null) return false;
        if(!kind.equals(row.get("kind"))) throw new IllegalArgumentException("任务类型与结果不匹配");
        if(save.applyAsInt(row)!=1 || tasks.succeed(id,executionId,state)!=1)
            throw new IllegalStateException("无法保存任务结果");
        versions.activateIfReady((String)row.get("library_code"),(UUID)row.get("document_id"));
        return true;
    }
}
