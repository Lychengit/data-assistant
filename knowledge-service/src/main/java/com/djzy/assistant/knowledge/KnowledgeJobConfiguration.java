package com.djzy.assistant.knowledge;

import com.xxl.job.core.executor.impl.XxlJobSpringExecutor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConditionalOnProperty(name="knowledge-service.jobs.enabled",havingValue="true")
public class KnowledgeJobConfiguration {
    @Bean
    XxlJobSpringExecutor knowledgeJobExecutor(
            @Value("${knowledge-service.jobs.admin-address}") String adminAddress,
            @Value("${knowledge-service.jobs.access-token}") String token,
            @Value("${knowledge-service.jobs.executor-address:}") String address,
            @Value("${knowledge-service.jobs.executor-ip:}") String ip,
            @Value("${knowledge-service.jobs.executor-port:9999}") int port,
            @Value("${knowledge-service.jobs.log-path:./data/xxl-job}") String logPath) {
        if(adminAddress.isBlank() || token.isBlank()) throw new IllegalStateException("缺少任务调度中心地址或执行器令牌");
        var executor=new XxlJobSpringExecutor();
        executor.setEnabled(true);
        executor.setAdminAddresses(adminAddress);
        executor.setTimeout(5);
        executor.setAppname("data-assistant-knowledge");
        executor.setAccessToken(token);
        executor.setAddress(address);
        executor.setIp(ip);
        executor.setPort(port);
        executor.setLogPath(logPath);
        executor.setLogRetentionDays(30);
        executor.setGlueEnabled(false);
        return executor;
    }
}
