package com.djzy.assistant.knowledge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.stereotype.Component;

@Component
public class PageIndexScheduler {
    private static final Logger log=LoggerFactory.getLogger(PageIndexScheduler.class);
    private final PageIndexClient client;
    private final PageIndexing indexing;
    public PageIndexScheduler(PageIndexClient client,PageIndexing indexing) { this.client=client;this.indexing=indexing; }
    @XxlJob("knowledgeDocumentIndex")
    public void process() {
        if(!client.ready()) return;
        try { indexing.processNext(); }
        catch(RuntimeException e) { log.warn("文档索引调度暂不可用：{}",e.getClass().getSimpleName()); throw e; }
    }
}
