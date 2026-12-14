package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.service.ChatService;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "agent-service.scheduled-tasks.enabled", havingValue = "true")
public class ScheduledTaskJob {
    private static final Logger log = LoggerFactory.getLogger(ScheduledTaskJob.class);
    private final ScheduledTasks tasks;
    private final ChatService chat;

    public ScheduledTaskJob(ScheduledTasks tasks, ChatService chat) {
        this.tasks = tasks;
        this.chat = chat;
    }

    @XxlJob("agentScheduledTaskScan")
    // 先处理过期领取，再把到期计划登记为执行记录，最后领取并启动待执行轮次。
    public void scan() {
        for (var run : tasks.expired()) {
            try { chat.recoverScheduledTurn(run); }
            catch (RuntimeException e) { log.warn("定时轮次恢复暂未完成 runId={}", run.id(), e); }
        }
        for (var card : tasks.rejections(null, null)) {
            try { chat.rejectRevokedConfirmation(card); }
            catch (RuntimeException e) { log.warn("已撤权定时确认清理未完成 turnId={}", card.turn(), e); }
        }
        for (int i = 0; i < 32; i++) {
            if (!tasks.enqueue()) break;
        }
        for (int i = 0; i < 8; i++) {
            var claim = tasks.claim();
            if (claim == null) return;
            try { chat.startScheduledTurn(claim); }
            catch (RuntimeException e) {
                log.warn("定时轮次未启动 runId={}", claim.run().id(), e);
                // The lease expires and the next sweep can check any partially recorded launch.
            }
        }
    }
}
