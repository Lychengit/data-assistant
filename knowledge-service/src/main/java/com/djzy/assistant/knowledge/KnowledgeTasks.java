package com.djzy.assistant.knowledge;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Short transactions for task ownership; external work never runs inside these methods. */
@Service
public class KnowledgeTasks {
    static final String PAGE_DUPLICATE_CLEANUP="pageindex_duplicate_cleanup";
    static final String DELETE_DOCUMENT="delete_document";
    static final String REPROCESS_DOCUMENT="reprocess_document";
    private final KnowledgeTaskMapper tasks;
    private final KnowledgeVersioning versions;
    public KnowledgeTasks(KnowledgeTaskMapper tasks, KnowledgeVersioning versions) { this.tasks=tasks; this.versions=versions; }

    public record Claimed(long id, UUID documentId, String kind, String detail, UUID executionId) {}
    public record Uncertain(long id, UUID documentId, String kind, String detail, UUID reconciliationId) {}

    /** Register a pending document index, serialized with operations on the same document. */
    @Transactional
    public void enqueuePendingDocumentIndex() {
        Map<String,Object> doc=tasks.pendingDocumentIndex();
        if(doc!=null && tasks.enqueue((UUID)doc.get("id"),"document_index",null,"{\"pageTaskScoped\":true}")!=1)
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
        if (kind==null || kind.isBlank()) throw new IllegalArgumentException("缺少任务类型");
        return claimFirst(List.of(kind),workerId);
    }

    @Transactional
    public Claimed claimMaintenance(String workerId) {
        return claimFirst(List.of(DELETE_DOCUMENT,REPROCESS_DOCUMENT),workerId);
    }

    private Claimed claimFirst(List<String> kinds,String workerId) {
        if (workerId==null || workerId.isBlank() || workerId.length()>128)
            throw new IllegalArgumentException("缺少任务类型或执行者");
        // 数据库短事务领取一个待处理任务。涉及模型、文件和索引组件的操作在离开事务后进行。
        Map<String,Object> row=tasks.next(kinds);
        if(row==null) return null;
        long id=((Number)row.get("id")).longValue();
        // 领取后分配本次执行编号，后续续期和写回以它判断是否仍是当前执行者。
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
        // 过期只说明调用方失联。将结果登记为待确认，由组件状态核验后再重试。
        String reason=row.get("cleanup_step") != null ? "外部清理结果待确认" : "执行状态待核实";
        if(tasks.reconcile(id,(UUID)row.get("execution_id"),reconciliationId,reason)!=1)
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
    public void confirmMissingParseObject(long id,UUID reconciliationId,String storageKey) {
        Map<String,Object> row=tasks.lockOwned(id,reconciliationId,"reconcile");
        if(row==null || !"parse".equals(row.get("kind")) || !storageKey.equals(row.get("parsed_key"))) return;
        if(!Boolean.TRUE.equals(row.get("missing_parse_object_retried"))) {
            if(tasks.retryMissingParseObject(id,reconciliationId,storageKey)!=1)
                throw new IllegalStateException("无法重新排队解析任务");
            return;
        }
        String reason="解析产物未保存，请重试";
        if(tasks.failParse((UUID)row.get("document_id"),reason)!=1 || tasks.resolve(id,reconciliationId,"failed",reason)!=1)
            throw new IllegalStateException("无法记录解析产物缺失");
    }

    @Transactional
    public boolean retryMissingPageIndex(long id,UUID reconciliationId) {
        return tasks.retryMissingPageIndex(id,reconciliationId)==1;
    }

    /** Retry the same already recorded deletion target. */
    @Transactional
    public boolean retryPageCleanup(long id,UUID reconciliationId) {
        return tasks.retryPageCleanup(id,reconciliationId)==1;
    }

    record PageCleanupTarget(String library,String keepIndexId) {}

    @Transactional
    public boolean enqueuePageCleanup(String library,UUID documentId,String indexId) {
        if(indexId==null || !indexId.matches("pi-[a-f0-9]{32}")) throw new IllegalArgumentException("无效的文档索引标识");
        if(pageCleanupTarget(tasks.pageCleanupDocument(library,documentId),indexId)==null
                || tasks.hasUnfinished(documentId) || tasks.hasPageCleanupFor(documentId,indexId)) return false;
        if(tasks.enqueue(documentId,PAGE_DUPLICATE_CLEANUP,null,"{\"indexId\":\""+indexId+"\"}")!=1)
            throw new IllegalStateException("无法创建重复索引清理任务");
        return true;
    }

    @Transactional
    public PageCleanupTarget pageCleanupTarget(Claimed task,String indexId) {
        return pageCleanupTarget(tasks.lockPageCleanup(task.id(),task.executionId()),indexId);
    }

    private PageCleanupTarget pageCleanupTarget(Map<String,Object> doc,String indexId) {
        if(doc==null) return null;
        String library=(String)doc.get("library_code");
        if("deleted".equals(doc.get("deletion_state"))) return new PageCleanupTarget(library,null);
        if(!"active".equals(doc.get("deletion_state")) || !"idle".equals(doc.get("reprocess_state"))) return null;
        String keepId=(String)doc.get("pageindex_id");
        if("historical".equals(doc.get("version_state"))) {
            Object cleanup=doc.get("historical_index_cleanup_state");
            return keepId==null && ("done".equals(cleanup) || "none".equals(cleanup))
                    ? new PageCleanupTarget(library,null) : null;
        }
        if(!"indexed".equals(doc.get("document_index_status")) || keepId==null || keepId.equals(indexId)) return null;
        return new PageCleanupTarget(library,keepId);
    }

    @Transactional
    public boolean completePageCleanup(Claimed task) {
        return tasks.lockPageCleanup(task.id(),task.executionId())!=null && tasks.succeed(task.id(),task.executionId(),"running")==1;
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
    public boolean confirmRelationFailed(long id, UUID reconciliationId, String reason) {
        Map<String,Object> row=tasks.lockOwned(id,reconciliationId,"reconcile");
        if(row==null) return false;
        if(!"relation_index".equals(row.get("kind"))) throw new IllegalArgumentException("任务类型与结果不匹配");
        if(tasks.failRelation((UUID)row.get("document_id"),reason)!=1 || tasks.resolve(id,reconciliationId,"failed",reason)!=1)
            throw new IllegalStateException("无法记录关系索引失败");
        return true;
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

    // 完成时先锁任务并复核执行编号，再更新资料状态和任务状态。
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
