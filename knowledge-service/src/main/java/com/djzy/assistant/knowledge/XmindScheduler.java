package com.djzy.assistant.knowledge;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.springframework.stereotype.Component;

@Component
public class XmindScheduler {
    private static final Logger log=LoggerFactory.getLogger(XmindScheduler.class);
    private final XmindProcessing processing;
    public XmindScheduler(XmindProcessing processing) { this.processing=processing; }
    @XxlJob("knowledgeXmindParse")
    public void process() {
        try { processing.processNext(); }
        catch (RuntimeException e) { log.warn("资料处理调度暂不可用：{}",e.getClass().getSimpleName()); throw e; }
    }
}
