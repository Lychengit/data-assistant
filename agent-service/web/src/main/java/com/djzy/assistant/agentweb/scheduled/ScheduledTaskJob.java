package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentweb.service.ChatService;
import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import com.xxl.job.core.handler.annotation.XxlJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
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

    @Bean
    XxlJobSpringExecutor scheduledTaskExecutor(
            @Value("${agent-service.scheduled-tasks.admin-address}") String adminAddress,
            @Value("${agent-service.scheduled-tasks.access-token}") String accessToken,
            @Value("${agent-service.scheduled-tasks.executor-address:}") String address,
            @Value("${agent-service.scheduled-tasks.executor-ip:}") String ip,
            @Value("${agent-service.scheduled-tasks.executor-port:9998}") int port,
            @Value("${agent-service.scheduled-tasks.log-path:./data/agent-xxl-job}") String logPath) {
        if (adminAddress.isBlank() || accessToken.isBlank())
            throw new IllegalStateException("定时任务已启用，须配置 XXL-JOB 调度地址和执行器令牌");
        var executor = new XxlJobSpringExecutor();
        executor.setEnabled(true);
        executor.setAdminAddresses(adminAddress);
        executor.setTimeout(5);
        executor.setAppname("data-assistant-agent");
        executor.setAccessToken(accessToken);
        executor.setAddress(address);
        executor.setIp(ip);
        executor.setPort(port);
        executor.setLogPath(logPath);
        executor.setLogRetentionDays(30);
        executor.setGlueEnabled(false);
        return executor;
    }

    @XxlJob("agentScheduledTaskScan")
    // 先处理过期领取，再把到期计划登记为执行记录，最后领取并启动待执行轮次。
    public void scan() {
        for (var run : tasks.expired()) {
            try { chat.recoverScheduledTurn(run); }
            catch (RuntimeException e) { log.warn("定时轮次恢复暂未完成 runId={}", run.id(), e); }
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
