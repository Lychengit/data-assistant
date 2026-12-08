package com.djzy.assistant.knowledge;

import com.xxl.job.core.context.XxlJobHelper;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.stereotype.Component;

@Component
public class HistoricalIndexJobs {
    private final HistoricalIndexCleanup cleanup;
    public HistoricalIndexJobs(HistoricalIndexCleanup cleanup) { this.cleanup=cleanup; }

    @XxlJob("knowledgeHistoricalRelationCleanup")
    public void relation() { cleanup.processNext(true,XxlJobHelper.getShardIndex(),XxlJobHelper.getShardTotal()); }

    @XxlJob("knowledgeHistoricalDocumentCleanup")
    public void document() { cleanup.processNext(false,XxlJobHelper.getShardIndex(),XxlJobHelper.getShardTotal()); }
}
