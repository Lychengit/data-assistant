package com.djzy.assistant.agentweb.session.bus;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import reactor.core.publisher.Flux;

/**
 * Redis 列表保留最近的会话事件供各实例按游标追读。逐条回复只写列表，只有停止通知走 Pub/Sub。
 * 缓存过期或订阅中断时，调用方仍可通过持久化回复和停止信号键恢复。
 */
public final class RedisMessageBus implements SessionEventBus {
    private static final Logger log = LoggerFactory.getLogger(RedisMessageBus.class);
    private static final TypeReference<Map<String, Object>> STOP_PAYLOAD = new TypeReference<>() {};
    private final StringRedisTemplate template;
    private final RedisConnectionFactory connectionFactory;
    private final String keyPrefix;
    private final Duration ttl;
    private final ObjectMapper mapper = new ObjectMapper();
    private final ChannelTopic stopTopic;
    private RedisMessageListenerContainer listener;

    public RedisMessageBus(
            StringRedisTemplate template, RedisConnectionFactory connectionFactory, String keyPrefix, Duration ttl) {
        this.template = template;
        this.connectionFactory = connectionFactory;
        this.keyPrefix = keyPrefix;
        this.ttl = ttl;
        this.stopTopic = new ChannelTopic(keyPrefix + "ch:agent-service:turn-stop");
    }

    @Override
    public void append(String slot, Map<String, Object> payload) {
        // 所有实例共享序列号。保留原有定宽游标及 JSON 的 entryId、payload 字段。
        Long seq = template.opsForValue().increment(keyPrefix + "seq");
        if (seq == null) throw new IllegalStateException("Redis 没有返回会话事件序号");
        String key = logKey(slot);
        template.opsForList().rightPush(key, encode(new Entry(BusEntryId.format(seq), payload)));
        template.opsForList().trim(key, -MAX_EVENTS, -1);
        template.expire(key, ttl);
    }

    @Override
    public List<Entry> readSince(String slot, String cursor, int limit) {
        List<String> raw = template.opsForList().range(logKey(slot), 0, -1);
        if (raw == null || raw.isEmpty()) return List.of();
        List<Entry> found = new ArrayList<>();
        for (String json : raw) {
            Entry entry;
            try {
                entry = mapper.readValue(json, Entry.class);
            } catch (Exception e) {
                throw new IllegalStateException("会话事件反序列化失败", e);
            }
            if (BusEntryId.isAfter(entry.entryId(), cursor)) {
                found.add(entry);
                if (limit > 0 && found.size() >= limit) break;
            }
        }
        return found;
    }

    @Override
    public void publishStop(Map<String, Object> signal) {
        template.convertAndSend(stopTopic.getTopic(), encode(signal));
    }

    @Override
    public Flux<Map<String, Object>> stopSignals() {
        // 订阅建立时才连接 Redis，订阅方关闭后立即移除自己的监听器。
        return Flux.create(sink -> {
            RedisMessageListenerContainer container = container();
            MessageListener subscriber = (message, pattern) -> {
                try {
                    sink.next(mapper.readValue(new String(message.getBody(), StandardCharsets.UTF_8), STOP_PAYLOAD));
                } catch (Exception e) {
                    log.warn("忽略无法读取的停止通知", e);
                }
            };
            container.addMessageListener(subscriber, stopTopic);
            sink.onDispose(() -> container.removeMessageListener(subscriber));
        });
    }

    private synchronized RedisMessageListenerContainer container() {
        if (listener == null) {
            RedisMessageListenerContainer created = new RedisMessageListenerContainer();
            created.setConnectionFactory(connectionFactory);
            created.afterPropertiesSet();
            created.start();
            listener = created;
        }
        return listener;
    }

    @Override
    public synchronized void close() {
        if (listener == null) return;
        try {
            listener.destroy();
        } catch (Exception e) {
            log.warn("关闭停止通知订阅容器失败", e);
        }
    }

    private String encode(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalStateException("会话消息序列化失败", e);
        }
    }

    private String logKey(String slot) {
        // 与既有共享日志使用相同的 Redis 键，切换时仍可从上一条游标续读。
        return keyPrefix + "log:agentscope:session:events:" + slot;
    }
}
