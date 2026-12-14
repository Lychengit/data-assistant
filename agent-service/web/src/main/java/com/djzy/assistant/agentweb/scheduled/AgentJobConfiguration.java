package com.djzy.assistant.agentweb.scheduled;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 核心执行器只注册一次。聊天计划与后台记忆提炼独立启用，岗位授权不控制平台维护任务。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnExpression("${agent-service.scheduled-tasks.enabled:false} or ${agent-service.memory.learning-enabled:false}")
class AgentJobConfiguration {
    @Bean
    XxlJobSpringExecutor agentJobExecutor(
            @Value("${agent-service.scheduled-tasks.admin-address}") String adminAddress,
            @Value("${agent-service.scheduled-tasks.access-token}") String accessToken,
            @Value("${agent-service.scheduled-tasks.executor-address:}") String address,
            @Value("${agent-service.scheduled-tasks.executor-ip:}") String ip,
            @Value("${agent-service.scheduled-tasks.executor-port:9998}") int port,
            @Value("${agent-service.scheduled-tasks.log-path:./data/agent-xxl-job}") String logPath) {
        if (adminAddress.isBlank() || accessToken.isBlank())
            throw new IllegalStateException("后台任务已启用，须配置 XXL-JOB 调度地址和执行器令牌");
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
}
