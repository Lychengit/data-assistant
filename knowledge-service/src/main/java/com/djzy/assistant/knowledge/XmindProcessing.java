package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** XMind parsing runs outside a transaction; only task ownership and results use short transactions. */
@Service
public class XmindProcessing {
    private static final Logger log = LoggerFactory.getLogger(XmindProcessing.class);
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskMapper taskMapper;
    private final ObjectStorage storage;
    private final KnowledgeTaskHeartbeat heartbeat;
    private final String workerId="xmind-"+UUID.randomUUID();
    public XmindProcessing(KnowledgeTasks tasks, KnowledgeTaskMapper taskMapper, ObjectStorage storage,KnowledgeTaskHeartbeat heartbeat) {
        this.tasks=tasks; this.taskMapper=taskMapper; this.storage=storage; this.heartbeat=heartbeat;
    }

    public void processNext() {
        var task=tasks.claim("parse",workerId);
        if(task==null) return;
        try (var ignored=heartbeat.watch(task)) { process(task); }
    }

    private void process(KnowledgeTasks.Claimed task) {
        String key="knowledge-parsed/"+task.documentId()+"/"+task.executionId()+".json";
        try {
            var source=taskMapper.parseSource(task.id(),task.executionId());
            if(source==null) throw new IllegalStateException("资料状态不允许解析");
            if(!parseAndStore(task,(String)source.get("storage_key"),key)) return;
        } catch (StorageOutcomeUnknown e) {
            log.warn("解析产物写入结果待核实 documentId={}",task.documentId());
            tasks.markReconcile(task.id(),task.executionId(),"解析产物写入结果待核实");
            return;
        } catch (Exception e) {
            log.warn("XMind 解析失败，documentId={}，异常类型={}",task.documentId(),e.getClass().getSimpleName());
            tasks.failParse(task.id(),task.executionId(),"解析失败，请检查原文件或存储后重试");
            return;
        }
        try {
            if(!tasks.completeParse(task.id(),task.executionId(),key)) {
                // A reconciler may need this execution's output; do not delete it here.
                log.warn("解析任务状态已变化，保留产物供核实 documentId={}",task.documentId());
            }
        } catch (Exception e) {
            // The database commit may have succeeded despite a lost response; keep the object for reconciliation.
            log.warn("解析结果保存待核实 documentId={} type={}",task.documentId(),e.getClass().getSimpleName());
            tasks.markReconcile(task.id(),task.executionId(),"解析结果保存状态待核实");
        }
    }

    // 解析后上传前登记目标路径，失联恢复时才能核对该对象是否已经存在。
    private boolean parseAndStore(KnowledgeTasks.Claimed task, String sourceKey, String key) throws Exception {
        Path temp=Files.createTempFile("knowledge-xmind-", ".json");
        try {
            try (InputStream input=storage.openStream(sourceKey).orElseThrow(() -> new IllegalStateException("原文件不可用"));
                 var output=Files.newOutputStream(temp)) {
                new XmindParser().parse(input,output);
            }
            long size=Files.size(temp);
            try (InputStream parsed=Files.newInputStream(temp)) {
                // Keep local parsing retryable. Only the current execution can register and upload the finished output.
                if(!tasks.setParseTarget(task.id(),task.executionId(),key)) return false;
                try {
                    if (!storage.putStreamIfAbsent(key,parsed,size)) throw new IllegalStateException("解析产物存储冲突");
                } catch (Exception e) {
                    // A failed response does not prove that object storage did not accept the write.
                    throw new StorageOutcomeUnknown(e);
                }
            }
            return true;
        } finally {
            try { Files.deleteIfExists(temp); } catch (Exception e) { log.warn("解析临时文件清理失败，documentId={}",task.documentId()); }
        }
    }

    private static final class StorageOutcomeUnknown extends Exception {
        StorageOutcomeUnknown(Exception cause) { super(cause); }
    }
}
