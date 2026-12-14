package com.djzy.assistant.agentweb.session.bus;

import java.util.List;
import java.util.Map;
import reactor.core.publisher.Flux;

/** 聊天续看按游标读取最近的事件，停止通知则需要立即推送到各实例。 */
public interface SessionEventBus extends AutoCloseable {
    int MAX_EVENTS = 1000;

    record Entry(String entryId, Map<String, Object> payload) {}

    void append(String slot, Map<String, Object> payload);

    /** 从游标之后开始，按追加顺序返回至多 limit 条。空游标从最早保留的事件读起。 */
    List<Entry> readSince(String slot, String cursor, int limit);

    void publishStop(Map<String, Object> signal);

    Flux<Map<String, Object>> stopSignals();

    @Override
    void close();
}
