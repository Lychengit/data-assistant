package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentweb.session.bus.SessionEventBus;
import com.djzy.assistant.agentweb.session.bus.SessionEventBus.Entry;
import com.djzy.assistant.common.sse.SseEvent;
import com.djzy.assistant.common.sse.SseEventType;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 跨实例续看。执行端按顺序写入临时事件，用户重连到其他实例时按游标拉取。
 * 每个会话只保留最近 1000 条事件，实时日志不可用时由 CrossInstanceTurnRelay 从会话存档补发。
 */
public final class LiveTurnChannel {

    private static final Logger log = LoggerFactory.getLogger(LiveTurnChannel.class);

    /** 信封字段：轮次号（收端据此丢掉别的轮次的事件）。 */
    private static final String FIELD_TURN_ID = "turnId";
    /** 信封字段：事件名（SSE 的 {@code event:} 那一行，用线名而不是枚举名，免得改枚举顺序就串了）。 */
    private static final String FIELD_EVENT = "event";
    /** 信封字段：事件的载荷（与线上 SSE 的 {@code data:} 完全同一份，收端不用二次加工）。 */
    private static final String FIELD_DATA = "data";

    private final SessionEventBus bus;
    private final int readLimit;

    public LiveTurnChannel(SessionEventBus bus, int readLimit) {
        this.bus = bus;
        this.readLimit = readLimit;
    }

    /**
     * 记一条「这一轮刚产出了这个事件」。
     *
     * <p>**失败不让这一轮炸掉**：这条记录只是「别的实例能不能实时看到」的问题，
     * 丢了它，跨副本续看会退回「等跑完整段补」的老办法（{@code CrossInstanceTurnRelay} 的兜底），
     * 用户仍然拿得到答案。把用户已经等到的回答判成失败，才是真的糟糕。
     */
    public void publishTurnEvent(String userId, String sessionId, String turnId, SseEvent event) {
        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put(FIELD_TURN_ID, turnId);
        envelope.put(FIELD_EVENT, event.type().wireName());
        envelope.put(FIELD_DATA, event.payload());
        try {
            bus.append(slot(userId, sessionId), envelope);
        } catch (RuntimeException e) {
            log.warn("记一条实时事件失败（跨副本续看会退回整段补）：sessionId={} turnId={}", sessionId, turnId, e);
        }
    }

    /**
     * 从游标之后读一批「这一轮」的事件（同步读；调用方负责放到弹性线程池上，别占住事件线程）。
     *
     * @param cursor 上一次读到的条目号；空串表示从头读
     * @return 这一批新事件 + **新游标**。游标一定要用返回的这个：日志里也可能夹着同一会话里
     *     别的轮次的条目，那些虽然不发给用户，也已经被读掉了，游标必须跟着往前走，否则会反复重读。
     */
    public Chunk readSince(String userId, String sessionId, String turnId, String cursor) {
        List<Entry> entries = bus.readSince(slot(userId, sessionId), cursor, readLimit);
        if (entries.isEmpty()) {
            return new Chunk(List.of(), cursor);
        }
        List<SseEvent> events = new ArrayList<>();
        String next = cursor;
        for (Entry entry : entries) {
            next = entry.entryId();
            SseEvent event = toEvent(entry.payload(), turnId);
            if (event != null) {
                events.add(event);
            }
        }
        return new Chunk(events, next);
    }

    /** 一批读回来的东西：要下发的事件，以及下次该从哪儿接着读。 */
    public record Chunk(List<SseEvent> events, String cursor) {}

    /** 把总线上的信封还原成 SSE 事件；不是这一轮的、或者事件名认不出来的，返回 {@code null}（跳过）。 */
    @SuppressWarnings("unchecked")
    private static SseEvent toEvent(Map<String, Object> envelope, String turnId) {
        if (!String.valueOf(turnId).equals(String.valueOf(envelope.get(FIELD_TURN_ID)))) {
            return null;
        }
        Object name = envelope.get(FIELD_EVENT);
        if (name == null) {
            return null;
        }
        Object data = envelope.get(FIELD_DATA);
        Map<String, Object> payload = data instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
        try {
            return SseEvent.of(SseEventType.fromWireName(String.valueOf(name)), payload);
        } catch (IllegalArgumentException e) {
            // 认不出来的事件名只跳过这一条：为了它把整条续看链路断掉，代价远大于收益。
            log.warn("总线上有一个认不出来的事件名，已跳过：{}", name);
            return null;
        }
    }

    /**
     * 一个会话在总线上的槽位号。
     *
     * <p>与轮次闸门共用同一套拼法（{@link TurnGateKeys}）：两者都是「这个会话」的键，
     * 拼法一致，跨实例才会认成同一行；各拼一次迟早会改歪一边。
     */
    private static String slot(String userId, String sessionId) {
        return TurnGateKeys.of(userId, sessionId);
    }
}
