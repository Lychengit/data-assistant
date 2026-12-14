package com.djzy.assistant.agentstate;

import io.agentscope.core.state.State;

/**
 * 「这个会话现在这一轮跑到哪了」的开始标记（T1-08）。
 *
 * <p>原生日志可能只来得及写入问题，或在第一条消息落库前就发生中断。
 * 这个标记在调用框架之前保存，结合跨实例会话锁判断正在执行、等待确认或已经中断。
 * 回放时使用稳定的提问标识比对日志，避免重复展示。
 *
 * <p>**可序列化要求**：框架用 Jackson 把 State 存成 JSON 再读回来，所以这个类必须有
 * 无参构造 + getter/setter（不要改成不可变对象）。
 */
public final class PlatformLiveTurnState implements State {

    /** 轮次 id。 */
    private String turnId;

    /** 这一轮是在哪台实例上跑的（排障用：能立刻分清「跑到一半挂了」和「还在跑」）。 */
    private String instanceId;

    /** 用户这一轮问的原话。 */
    private String text;

    /** 开跑时刻（epoch 毫秒）。 */
    private long startedAtMs;

    /** 原始提问的标识和时间，确认续跑时复制。 */
    private String messageTurnId;
    private Long questionAtMs;

    public PlatformLiveTurnState() {}

    public PlatformLiveTurnState(String turnId, String instanceId, String text, long startedAtMs) {
        this.turnId = turnId;
        this.instanceId = instanceId;
        this.text = text;
        this.startedAtMs = startedAtMs;
    }

    public String getMessageTurnId() {
        return messageTurnId;
    }

    public void setMessageTurnId(String messageTurnId) {
        this.messageTurnId = messageTurnId;
    }

    public Long getQuestionAtMs() {
        return questionAtMs;
    }

    public void setQuestionAtMs(Long questionAtMs) {
        this.questionAtMs = questionAtMs;
    }

    public String getTurnId() {
        return turnId;
    }

    public void setTurnId(String turnId) {
        this.turnId = turnId;
    }

    public String getInstanceId() {
        return instanceId;
    }

    public void setInstanceId(String instanceId) {
        this.instanceId = instanceId;
    }

    public String getText() {
        return text;
    }

    public void setText(String text) {
        this.text = text;
    }

    public long getStartedAtMs() {
        return startedAtMs;
    }

    public void setStartedAtMs(long startedAtMs) {
        this.startedAtMs = startedAtMs;
    }
}
