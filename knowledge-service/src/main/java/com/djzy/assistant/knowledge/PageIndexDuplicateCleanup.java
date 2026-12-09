package com.djzy.assistant.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.xxl.job.core.handler.annotation.XxlJob;
import com.xxl.job.core.context.XxlJobHelper;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class PageIndexDuplicateCleanup {
    private static final Logger log=LoggerFactory.getLogger(PageIndexDuplicateCleanup.class);
    private final KnowledgeTaskMapper mapper;
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskHeartbeat heartbeat;
    private final PageIndexClient pageIndex;
    private final ObjectMapper json;
    private final String workerId="pageindex-cleanup-"+UUID.randomUUID();

    public PageIndexDuplicateCleanup(KnowledgeTaskMapper mapper,KnowledgeTasks tasks,KnowledgeTaskHeartbeat heartbeat,
            PageIndexClient pageIndex,ObjectMapper json) {
        this.mapper=mapper;
        this.tasks=tasks;
        this.heartbeat=heartbeat;
        this.pageIndex=pageIndex;
        this.json=json;
    }

    @XxlJob("knowledgePageIndexDuplicateCleanup")
    public void run() {
        int shard=Math.max(0,XxlJobHelper.getShardIndex());
        int shards=Math.max(1,XxlJobHelper.getShardTotal());
        for(String library:mapper.pageIndexLibraries(shard,shards)) {
            try { enqueue(library); }
            catch(RuntimeException e) {
                log.warn("重复索引扫描暂不可用 library={}",library,e);
            }
        }
        for(int i=0;i<10;i++) {
            var task=tasks.claim(KnowledgeTasks.PAGE_DUPLICATE_CLEANUP,workerId);
            if(task==null) return;
            try(var ignored=heartbeat.watch(task)) { delete(task); }
        }
    }

    private void enqueue(String library) {
        int offset=0;
        do {
            var page=pageIndex.completedIndexes(library,offset);
            if(!"ok".equals(page.path("status").asText())) return;
            Map<UUID,ArrayList<String>> candidates=new HashMap<>();
            for(var item:page.path("indexes")) {
                UUID document=UUID.fromString(item.path("documentId").asText());
                candidates.computeIfAbsent(document,key -> new ArrayList<>()).add(item.path("indexId").asText());
            }
            if(!candidates.isEmpty()) {
                var documentIds=candidates.keySet().stream().map(UUID::toString).toList();
                for(var doc:mapper.pageCleanupDocuments(library,documentIds)) {
                    UUID document=(UUID)doc.get("id");
                    String keepId=(String)doc.get("pageindex_id");
                    boolean deleted="deleted".equals(doc.get("deletion_state"));
                    if(keepId==null && !deleted && !Boolean.TRUE.equals(doc.get("historical_cleanup_done"))) continue;
                    for(String indexId:candidates.get(document)) {
                        if((deleted || !indexId.equals(keepId)) && tasks.enqueuePageCleanup(library,document,indexId)) break;
                    }
                }
            }
            var next=page.path("nextOffset");
            if(next.isNull()) return;
            int previousOffset=offset;
            offset=next.asInt(-1);
            if(offset<=previousOffset) throw new IllegalStateException("索引分页结果无效");
        } while(true);
    }

    private void delete(KnowledgeTasks.Claimed task) {
        try {
            String indexId=json.readTree(task.detail()).path("indexId").asText();
            if(!indexId.matches("pi-[a-f0-9]{32}")) throw new IllegalStateException("无效的待清理文档索引");
            var target=tasks.pageCleanupTarget(task,indexId);
            if(target==null) {
                tasks.finish(task.id(),task.executionId(),"cancelled","资料状态或保留索引已变化");
                return;
            }
            var result=pageIndex.deleteExtraIndex(target.library(),task.documentId(),indexId,target.keepIndexId());
            if(!"deleted".equals(result.path("status").asText()))
                throw new IllegalStateException("重复索引暂不可清理");
            tasks.completePageCleanup(task);
        } catch(Exception e) {
            log.warn("重复索引清理等待重试 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.finish(task.id(),task.executionId(),"failed","重复索引清理未完成，等待重试");
        }
    }
}
