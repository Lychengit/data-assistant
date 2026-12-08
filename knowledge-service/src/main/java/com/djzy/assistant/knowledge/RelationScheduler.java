package com.djzy.assistant.knowledge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.stereotype.Component;

@Component
public class RelationScheduler {
    private static final Logger log=LoggerFactory.getLogger(RelationScheduler.class);
    private final LightRagClient client;
    private final RelationIndexing indexing;
    public RelationScheduler(LightRagClient client,RelationIndexing indexing) { this.client=client; this.indexing=indexing; }
    @XxlJob("knowledgeRelationIndex")
    public void process() {
        if (!client.ready()) return;
        try { indexing.processNext(); }
        catch(RuntimeException e) { log.warn("索引调度暂不可用：{}",e.getClass().getSimpleName()); throw e; }
    }
}
