package com.djzy.assistant.common.api;

import java.time.Duration;

/** 调用方等待时间覆盖网关转发预算。昂贵读取在网关只执行一次。 */
public final class EndpointCallTiming {
    public static final Duration KNOWLEDGE_DOWNSTREAM_TIMEOUT = Duration.ofSeconds(130);
    public static final Duration KNOWLEDGE_GATEWAY_TIMEOUT = KNOWLEDGE_DOWNSTREAM_TIMEOUT.plusSeconds(10);
    public static final Duration WRITE_GATEWAY_TIMEOUT = Duration.ofSeconds(35);

    private EndpointCallTiming() {}

    public static boolean isKnowledgeSearch(String endpointCode) {
        return "knowledge.search".equals(endpointCode);
    }

    /** 绝对截止时间来自执行上下文，旧调用方无截止时间时继续使用单端超时上限。 */
    public static Duration limit(Duration cap, long deadlineEpochMs) {
        if (deadlineEpochMs <= 0) return cap;
        long left = deadlineEpochMs - System.currentTimeMillis();
        return Duration.ofMillis(Math.min(cap.toMillis(), Math.max(0, left)));
    }
}
