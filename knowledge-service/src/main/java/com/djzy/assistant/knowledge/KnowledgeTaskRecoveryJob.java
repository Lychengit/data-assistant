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
    private final long staleAfterSeconds;

    public KnowledgeTaskRecoveryJob(KnowledgeTasks tasks,KnowledgeTaskMapper mapper,LightRagClient relation,
            PageIndexClient pageIndex,ObjectStorage storage,@Value("${knowledge-service.jobs.stale-after-seconds:120}") long staleAfterSeconds,
            @Value("${knowledge-service.jobs.heartbeat-seconds:15}") long heartbeatSeconds) {
        if(heartbeatSeconds<1 || staleAfterSeconds<heartbeatSeconds*3)
            throw new IllegalArgumentException("任务失联时间须至少为心跳间隔的三倍");
        this.tasks=tasks; this.mapper=mapper; this.relation=relation;
        this.pageIndex=pageIndex; this.storage=storage; this.staleAfterSeconds=staleAfterSeconds;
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
            try {
                switch(kind) {
                    case "parse" -> verifyParse(id,execution,document,(String)row.get("parsed_key"));
                    case "document_index" -> {
                        var indexId=pageIndex.findCompletedDocument(library,document).path("indexId");
                        if(indexId.isTextual()) tasks.confirmDocumentIndex(id,execution,indexId.asText());
                    }
                    case "relation_index" -> {
                        var status=relation.documentStatus(library,document);
                        if("found".equals(status.path("status").asText()) && "processed".equals(status.path("documentStatus").asText()))
                            tasks.confirmRelation(id,execution,"indexed");
                    }
                    default -> throw new IllegalStateException("无法核实的任务类型");
                }
            } catch(RuntimeException e) {
                log.warn("任务状态暂不可核实 kind={} documentId={} type={}",kind,document,e.getClass().getSimpleName());
            } finally {
                mapper.touchUncertain(id,execution);
            }
        }
    }

    private void verifyParse(long id,UUID execution,UUID document,String key) {
        if(key==null) {
            tasks.retryParseWithoutTarget(id,execution);
            return;
        }
        String prefix="knowledge-parsed/"+document+"/";
        if(!key.startsWith(prefix) || !key.substring(prefix.length()).matches("[0-9a-f-]{36}\\.json"))
            throw new IllegalStateException("解析产物路径与任务不匹配");
        // Both the filesystem and S3 implementations publish an immutable
        // target only after the entire parsed output has been written.
        if(storage.exists(key)) tasks.confirmParse(id,execution,key);
    }
}
