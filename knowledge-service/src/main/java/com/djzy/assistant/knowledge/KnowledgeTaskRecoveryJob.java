package com.djzy.assistant.knowledge;

import com.xxl.job.core.handler.annotation.XxlJob;
import com.djzy.assistant.common.storage.ObjectStorage;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Heartbeat expiry means unknown, not that a component has stopped. */
@Component
public class KnowledgeTaskRecoveryJob {
    private static final Logger log=LoggerFactory.getLogger(KnowledgeTaskRecoveryJob.class);
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskMapper mapper;
    private final LightRagClient relation;
    private final PageIndexClient pageIndex;
    private final ObjectStorage storage;
    private final KnowledgeDocumentMaintenance maintenance;
    private final KnowledgeUploadCleanup uploads;
    private final long staleAfterSeconds;

    public KnowledgeTaskRecoveryJob(KnowledgeTasks tasks,KnowledgeTaskMapper mapper,LightRagClient relation,
            PageIndexClient pageIndex,ObjectStorage storage,KnowledgeDocumentMaintenance maintenance,KnowledgeUploadCleanup uploads,
            @Value("${knowledge-service.jobs.stale-after-seconds:120}") long staleAfterSeconds,
            @Value("${knowledge-service.jobs.heartbeat-seconds:15}") long heartbeatSeconds) {
        if(heartbeatSeconds<1 || staleAfterSeconds<heartbeatSeconds*3)
            throw new IllegalArgumentException("任务失联时间须至少为心跳间隔的三倍");
        this.tasks=tasks; this.mapper=mapper; this.relation=relation;
        this.pageIndex=pageIndex; this.storage=storage; this.maintenance=maintenance; this.staleAfterSeconds=staleAfterSeconds;
        this.uploads=uploads;
    }

    @XxlJob("knowledgeTaskRecoveryScan")
    public void scan() {
        for(int i=0;i<100;i++) if(tasks.markStaleAfter(staleAfterSeconds)==null) break;
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(10);
        for(var row:mapper.uncertainTasks()) {
            if(System.nanoTime()>=deadline) break;
            long id=((Number)row.get("id")).longValue();
            UUID execution=(UUID)row.get("execution_id");
            UUID document=(UUID)row.get("document_id");
            String kind=(String)row.get("kind");
            String library=(String)row.get("library_code");
            String reason=null;
            try {
                switch(kind) {
                    case "parse" -> reason=verifyParse(id,execution,document,(String)row.get("parsed_key"));
                    case "document_index" -> {
                        String taskId=Boolean.TRUE.equals(row.get("page_task_scoped"))?Long.toString(id):null;
                        var outcome=pageIndex.findCompletedDocument(library,document,taskId,(String)row.get("pageindex_id"));
                        var indexId=outcome.path("indexId");
                        if(indexId.isTextual()) tasks.confirmDocumentIndex(id,execution,indexId.asText());
                        else if ("missing".equals(outcome.path("status").asText())
                                && mapper.cancelMissingPageIndexForDeletion(id, execution) == 0)
                            tasks.retryMissingPageIndex(id, execution);
                    }
                    case KnowledgeTasks.PAGE_DUPLICATE_CLEANUP -> tasks.retryPageCleanup(id,execution);
                    case KnowledgeTasks.DELETE_DOCUMENT, KnowledgeTasks.REPROCESS_DOCUMENT -> {
                        if (row.get("cleanup_step") instanceof String step) {
                            reason = maintenance.reconcileCleanup(id, execution, document, library,
                                    KnowledgeTasks.DELETE_DOCUMENT.equals(kind), step);
                        } else {
                            mapper.retryMaintenanceBetweenSteps(id,execution);
                        }
                    }
                    case "relation_index" -> {
                        var status=relation.documentStatus(library,document);
                        if(LightRagClient.isProcessed(status))
                            tasks.confirmRelation(id,execution,"indexed");
                        else if ("found".equals(status.path("status").asText())
                                && "duplicate".equals(status.path("documentStatus").asText()))
                            tasks.confirmRelation(id,execution,"duplicate");
                    }
                    default -> throw new IllegalStateException("无法核实的任务类型");
                }
            } catch(RuntimeException e) {
                log.warn("任务状态暂不可核实 kind={} documentId={} type={}",kind,document,e.getClass().getSimpleName());
            } finally {
                mapper.touchUncertain(id,execution,reason);
            }
        }
        uploads.cleanRejected();
    }

    private String verifyParse(long id,UUID execution,UUID document,String key) {
        if(key==null) {
            tasks.retryParseWithoutTarget(id,execution);
            return null;
        }
        String prefix="knowledge-parsed/"+document+"/";
        if(!key.startsWith(prefix) || !key.substring(prefix.length()).matches("[0-9a-f-]{36}\\.json"))
            throw new IllegalStateException("解析产物路径与任务不匹配");
        boolean exists;
        try {
            // S3 HEAD may return 404 for either a missing key or a missing bucket.
            // A successful prefix listing distinguishes absence from a storage error.
            exists=storage.exists(key) || storage.list(key).contains(key);
        } catch(RuntimeException e) {
            log.warn("解析产物暂不可查询 documentId={} type={}",document,e.getClass().getSimpleName());
            return "解析产物暂不可查询，等待对象存储恢复";
        }
        if(exists) tasks.confirmParse(id,execution,key);
        else tasks.confirmMissingParseObject(id,execution,key);
        return null;
    }
}
