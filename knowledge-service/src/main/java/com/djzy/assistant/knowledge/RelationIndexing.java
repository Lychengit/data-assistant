package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class RelationIndexing {
    private static final Logger log=LoggerFactory.getLogger(RelationIndexing.class);
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskMapper taskMapper;
    private final ObjectStorage storage;
    private final ObjectMapper mapper;
    private final LightRagClient client;
    private final KnowledgeTaskHeartbeat heartbeat;
    private final String workerId="lightrag-"+UUID.randomUUID();
    public RelationIndexing(KnowledgeTasks tasks,KnowledgeTaskMapper taskMapper,ObjectStorage storage,ObjectMapper mapper,LightRagClient client,KnowledgeTaskHeartbeat heartbeat) {
        this.tasks=tasks; this.taskMapper=taskMapper; this.storage=storage; this.mapper=mapper; this.client=client; this.heartbeat=heartbeat;
    }
    public void processNext() {
        tasks.enqueuePendingRelationIndex();
        var task=tasks.claim("relation_index",workerId);
        if(task!=null) {
            try (var ignored=heartbeat.watch(task)) { process(task); }
        }
        recoverNext();
    }

    // 先向集合对应的 LightRAG 工作区核对已有状态，确认后复用结果或调用 SDK 恢复。
    private void recoverNext() {
        var row=taskMapper.takeRelationRecoveryCandidate();
        if(row==null) return;
        long id=((Number)row.get("id")).longValue();
        UUID reconciliationId=(UUID)row.get("execution_id");
        UUID document=(UUID)row.get("document_id");
        try {
            var result=client.recoverDocument((String)row.get("library_code"),document);
            if(LightRagClient.isProcessed(result)) {
                tasks.confirmRelation(id,reconciliationId,"indexed");
            } else if ("found".equals(result.path("status").asText())
                    && "duplicate".equals(result.path("documentStatus").asText())) {
                tasks.confirmRelation(id,reconciliationId,"duplicate");
            } else if(LightRagClient.isFailedAndCleaned(result)) {
                tasks.confirmRelationFailed(id,reconciliationId,"关系索引建立失败，请检查模型服务后重试");
            }
        } catch(RuntimeException e) {
            log.warn("关系索引恢复结果待核实 documentId={} type={}",document,e.getClass().getSimpleName());
        }
    }

    // 按资料格式准备文本并保留源文件标识，同时让任务编号控制结果写回。
    private void process(KnowledgeTasks.Claimed task) {
        Map<String,Object> input;
        try {
            var doc=taskMapper.relationIndexSource(task.id(),task.executionId());
            if(doc==null) {
                tasks.finish(task.id(),task.executionId(),"cancelled","资料或知识库状态已变化");
                return;
            }
            String source=(String)doc.get("storage_key");
            String text=switch ((String)doc.get("content_format")) {
                case "pdf" -> pdfText(source);
                case "markdown" -> markdownText(source);
                case "xmind" -> render((String)doc.get("parsed_storage_key"));
                default -> throw new IllegalArgumentException("资料格式尚未接入关系索引");
            };
            if(text.isBlank()) {
                tasks.failRelationBeforeCall(task.id(),task.executionId(),"资料未提取到可索引的文字");
                return;
            }
            input=Map.of("library",doc.get("library_code"),"documentId",task.documentId().toString(),"text",text);
        } catch(Exception e) {
            log.warn("关系索引准备失败 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.failRelationBeforeCall(task.id(),task.executionId(),"无法读取解析结果，请检查存储后重试");
            return;
        }
        try {
            JsonNode result=client.invoke("/internal/index",input,Duration.ofMinutes(30));
            String status=result.path("status").asText();
            if (!"duplicate".equals(status) && !"indexed".equals(status)) throw new IllegalStateException("索引状态无效");
            if(!tasks.completeRelation(task.id(),task.executionId(),status))
                log.warn("关系索引结果未登记，任务状态已变化 documentId={}",task.documentId());
        } catch(InternalModelClient.RequestNotSent e) {
            log.warn("关系索引请求未发出 documentId={} reason={}", task.documentId(), e.getMessage());
            tasks.failRelationBeforeCall(task.id(),task.executionId(),e.getMessage());
        } catch(Exception e) {
            log.warn("关系索引结果待核实 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.markReconcile(task.id(),task.executionId(),"关系索引结果待核实");
        }
    }
    private InputStream open(String key) throws IOException {
        return storage.openStream(key).orElseThrow(()->new IOException("资料文件不可用"));
    }

    private String pdfText(String key) throws IOException {
        // PDFBox requires random access. Spool the original file without loading its binary into the heap.
        var file=Files.createTempFile("knowledge-relation-", ".pdf");
        try {
            try(var input=open(key)) {
                Files.copy(input,file,StandardCopyOption.REPLACE_EXISTING);
            }
            try(var pdf=Loader.loadPDF(file.toFile(),IOUtils.createTempFileOnlyStreamCache())) {
                var stripper=new PDFTextStripper();
                stripper.setSortByPosition(true);
                var text=new StringWriter();
                stripper.writeText(pdf,text);
                return text.toString();
            }
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private String markdownText(String key) throws IOException {
        try(var input=new InputStreamReader(open(key),StandardCharsets.UTF_8.newDecoder())) {
            var text=new StringWriter();
            input.transferTo(text);
            return text.toString();
        }
    }

    private String render(String key) throws IOException {
        if(key==null) throw new IllegalStateException("缺少解析结果");
        JsonNode root;
        try(InputStream in=open(key)) { root=mapper.readTree(in); }
        StringBuilder text=new StringBuilder();
        for(JsonNode sheet:root.path("sheets")) {
            String sheetName=sheet.path("source").path("title").asText("");
            if(!sheetName.isBlank()) text.append("画布：").append(sheetName).append('\n');
            for(JsonNode node:sheet.path("nodes")) {
                StringBuilder path=new StringBuilder();
                for(JsonNode segment:node.path("path")) if(!segment.asText().isBlank()) {
                    if(!path.isEmpty())path.append(" / "); path.append(segment.asText());
                }
                if(!path.isEmpty())text.append(path).append('\n');
                String notes=node.path("source").path("notes").path("plain").path("content").asText("");
                if(!notes.isBlank()) text.append(notes).append('\n');
            }
        }
        return text.toString();
    }
}
