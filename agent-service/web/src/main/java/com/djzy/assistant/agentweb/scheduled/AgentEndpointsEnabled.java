package com.djzy.assistant.agentweb.scheduled;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** 即使未部署计划执行器，配置了网关入站验签后仍可使用记忆和个人技能。 */
public final class AgentEndpointsEnabled implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        var env = context.getEnvironment();
        return !env.getProperty("agent-service.inbound-gateway-secret", "").isBlank()
                || env.getProperty("agent-service.scheduled-tasks.enabled", Boolean.class, false);
    }
}
