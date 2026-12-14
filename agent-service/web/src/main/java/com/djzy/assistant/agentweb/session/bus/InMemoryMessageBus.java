package com.djzy.assistant.agentweb.session.bus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

/** 单实例开发和测试使用。跨实例续看和停止推送需配置 Redis。 */
public final class InMemoryMessageBus implements SessionEventBus {
    private final Map<String, ArrayDeque<Entry>> logs = new ConcurrentHashMap<>();
    private final AtomicLong seq = new AtomicLong();
    private final Sinks.Many<Map<String, Object>> stops = Sinks.many().multicast().directBestEffort();

    @Override
    public void append(String slot, Map<String, Object> payload) {
        var entries = logs.computeIfAbsent(slot, key -> new ArrayDeque<>());
        // 同一会话按发号顺序追加，读取时不会看到仅发号而尚未入队的空档。
        synchronized (entries) {
            entries.addLast(new Entry(BusEntryId.format(seq.incrementAndGet()), payload));
            if (entries.size() > MAX_EVENTS) entries.removeFirst();
        }
    }

    @Override
    public List<Entry> readSince(String slot, String cursor, int limit) {
        var entries = logs.get(slot);
        if (entries == null) return List.of();
        List<Entry> found = new ArrayList<>();
        synchronized (entries) {
            for (Entry entry : entries) {
                if (BusEntryId.isAfter(entry.entryId(), cursor)) {
                    found.add(entry);
                    if (limit > 0 && found.size() >= limit) break;
                }
            }
        }
        return found;
    }

    @Override
    public void publishStop(Map<String, Object> signal) {
        stops.tryEmitNext(signal);
    }

    @Override
    public Flux<Map<String, Object>> stopSignals() {
        return stops.asFlux();
    }

    @Override
    public void close() {
        stops.tryEmitComplete();
        logs.clear();
    }
}
