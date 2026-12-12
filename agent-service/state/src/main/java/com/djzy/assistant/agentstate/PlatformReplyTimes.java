package com.djzy.assistant.agentstate;

import io.agentscope.core.state.State;
import java.util.Map;

/** 共享会话状态中的正文首发时间，按原始提问标识索引。 */
public record PlatformReplyTimes(Map<String, Long> byTurn) implements State {
    public static final String KEY = "platform_reply_times";

    public PlatformReplyTimes {
        byTurn = Map.copyOf(byTurn);
    }
}
