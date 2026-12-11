package com.djzy.assistant.knowledge;

import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Indexing runs outside database transactions; errors preserve an uncertain outcome. */
@Service
public class PageIndexing {
    private static final Logger log=LoggerFactory.getLogger(PageIndexing.class);
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskMapper mapper;
    private final PageIndexClient client;
    private final KnowledgeTaskHeartbeat heartbeat;
    private final String workerId="pageindex-"+UUID.randomUUID();

    public PageIndexing(KnowledgeTasks tasks,KnowledgeTaskMapper mapper,PageIndexClient client,KnowledgeTaskHeartbeat heartbeat) {
        this.tasks=tasks; this.mapper=mapper; this.client=client; this.heartbeat=heartbeat;
    }

    public void processNext() {
        tasks.enqueuePendingDocumentIndex();
        var task=tasks.claim("document_index",workerId);
        if(task==null) return;
        try (var ignored=heartbeat.watch(task)) {
            process(task);
        }
    }

    // 带当前资料和任务编号调用 PageIndex，组件确认建成后登记实际索引编号。
    private void process(KnowledgeTasks.Claimed task) {
        Map<String,Object> input;
        try {
            var doc=mapper.documentIndexSource(task.id(),task.executionId());
            if(doc==null) {
                tasks.finish(task.id(),task.executionId(),"cancelled","资料或知识库状态已变化");
                return;
            }
            input=new HashMap<>(Map.of("library",doc.get("library_code"),"documentId",task.documentId().toString()));
            if(Boolean.TRUE.equals(doc.get("page_task_scoped"))) input.put("taskId",Long.toString(task.id()));
        } catch (RuntimeException e) {
            log.warn("文档索引准备失败 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.failDocumentIndex(task.id(),task.executionId(),"无法读取待索引资料，请检查后重试");
            return;
        }
        try {
            var result=client.invoke("/internal/index",input,Duration.ofMinutes(30));
            if("invalid_source".equals(result.path("status").asText())) {
                tasks.failDocumentIndex(task.id(),task.executionId(),"资料没有可建立文档索引的结构或文字");
                return;
            }
            String indexId=result.path("indexId").asText();
            if(!"indexed".equals(result.path("status").asText()) || !indexId.matches("pi-[a-f0-9]{32}"))
                throw new IllegalStateException("索引返回无效");
            if(!tasks.completeDocumentIndex(task.id(),task.executionId(),indexId))
                log.warn("文档索引结果未登记，任务状态已变化 documentId={}",task.documentId());
        } catch(InternalModelClient.RequestNotSent e) {
            log.warn("文档索引请求未发出 documentId={} reason={}", task.documentId(), e.getMessage());
            tasks.failDocumentIndex(task.id(),task.executionId(),e.getMessage());
        } catch(Exception e) {
            // A failed response does not prove that the request stopped or the database rolled back.
            log.warn("文档索引结果待核实 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.markReconcile(task.id(),task.executionId(),"文档索引结果待核实");
        }
    }
}
