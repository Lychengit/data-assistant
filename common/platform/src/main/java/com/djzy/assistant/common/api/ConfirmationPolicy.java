package com.djzy.assistant.common.api;

/** 由业务接口声明的人工确认策略。授权、写入跟踪和重试仍按各自的规则执行。 */
public enum ConfirmationPolicy {
    /** 读接口直接执行，写接口先请求用户确认。 */
    DEFAULT,
    /** 此接口已明确选择免二次确认。 */
    NONE;

    public boolean requiresConfirmation(boolean write) {
        return this == DEFAULT && write;
    }
}
