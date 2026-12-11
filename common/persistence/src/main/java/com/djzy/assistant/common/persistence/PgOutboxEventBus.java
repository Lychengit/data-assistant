package com.djzy.assistant.common.persistence;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.bus.AgentEventCodec;
import com.djzy.assistant.common.bus.EventQueue;
import com.djzy.assistant.common.bus.QueueRecord;
import com.djzy.assistant.common.bus.QueueStats;
import com.djzy.assistant.spi.AgentEvent;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;

/**
 * PG Outbox 队列（§19.6 / ADR-10）：事件先落 {@code event_outbox} 表，消费者再从表里拉。
 *
 * <p>为什么队列是**表**而不是消息中间件：骨架期要的是「事件不丢 + 可重放 + 零额外中间件」，
 * 表天然满足（事务内写入、重启不丢、按 {@code event_id} 幂等）。Redis Stream 是同一端口下的另一种实现。
 *
 * <p>三个必须知道的口径：
 * <ul>
 *   <li>{@code poll} **不加行锁**：语义是 at-least-once，重复投递由事实表的 {@code event_id} 唯一键吸收
 *       （多消费者只会做重复功，不会写重，§19.6）；
 *   <li>失败走 {@code nack}：{@code attempts + 1} 并退避，到上限由消费者调 {@link #deadLetter}；
 *   <li>{@code deadLetter} 先写死信表再标已投递：中间崩溃只会留下重复死信（可见），不会丢事件。
 * </ul>
 *
 * <p>退避判断用**数据库时钟**（{@code next_attempt_at <= now()}）而不是应用传入的时间戳：
 * 应用与 PG 的时区/时钟只要有一点不一致，退避窗口就会变成 8 小时静默积压。
 *
 * <p>默认 SQL 是 PostgreSQL 方言（{@code ?::jsonb}）；测试用 H2 时传 {@code postgres=false}
 * 走等列序的纯文本变体，与 {@link JdbcConfigAuditWriter} 同一套做法。
 */
public final class PgOutboxEventBus implements EventQueue {

    public static final String TYPE = "pg-outbox";

    /** 退避上限：重试间隔按 2^n 秒增长，但不超过 30s。 */
    private static final Duration MAX_BACKOFF = Duration.ofSeconds(30);

    private final SqlMapper sqlMapper;
    private final boolean postgres;

    public PgOutboxEventBus(DataSource dataSource) {
        this(dataSource, true);
    }

    public PgOutboxEventBus(DataSource dataSource, boolean postgres) {
        this.sqlMapper = new SqlMapper(dataSource, PgOutboxEventBus.class);
        this.postgres = postgres;
    }

    @Override
    public String type() {
        return TYPE;
    }

    /** 入队。重复入队（重放）不产生第二行：{@code event_id} 唯一。 */
    @Override
    public void publish(AgentEvent event) {
        sqlMapper.write(postgres ? "publishPostgres" : "publishH2", params(
                "eventId", event.eventId(),
                "sessionId", event.sessionId(),
                "turnId", event.turnId(),
                "payload", AgentEventCodec.encode(event),
                "createdAt", Timestamp.from(java.time.Instant.ofEpochMilli(event.timestampEpochMs()))));
    }

    @Override
    public List<QueueRecord> poll(int max) {
        if (max <= 0) {
            return List.of();
        }
        return sqlMapper.rows("poll", params("max", max), rs -> new QueueRecord(
                        rs.getString("id"),
                        AgentEventCodec.decode(rs.getString("payload")),
                        rs.getInt("attempts")));
    }

    @Override
    public void ack(List<QueueRecord> records) {
        if (records == null || records.isEmpty()) {
            return;
        }
        Timestamp now = Timestamp.from(java.time.Instant.now());
        // 先把位点转为 BIGINT 参数，再一次确认整批已经落库的事件。
        sqlMapper.write("ack", params("at", now, "ids", records.stream().map(PgOutboxEventBus::numericId).toList()));
    }

    @Override
    public void nack(List<QueueRecord> records, String reason) {
        if (records == null || records.isEmpty()) {
            return;
        }
        List<Map<String, Object>> args = new ArrayList<>(records.size());
        for (QueueRecord record : records) {
            Duration backoff = backoffFor(record.attempts() + 1);
            args.add(params("retryAt", Timestamp.from(java.time.Instant.now().plus(backoff)), "id", numericId(record)));
        }
        sqlMapper.write("nack", params("records", args, "reason", truncate(reason)));
    }

    @Override
    public void deadLetter(QueueRecord record, String reason) {
        sqlMapper.write(postgres ? "deadLetterPostgres" : "deadLetterH2", params(
                "eventId", record.eventId(),
                "payload", AgentEventCodec.encode(record.event()),
                "error", truncate(reason),
                "retryCount", record.attempts() + 1,
                "createdAt", Timestamp.from(java.time.Instant.now())));
        sqlMapper.write("markDelivered", params("deliveredAt", Timestamp.from(java.time.Instant.now()), "id", numericId(record)));
    }

    /** 队列位点在 PG 侧是 {@code BIGSERIAL}；QueueRecord.id 是对外不透明的字符串，这里只做本实现的解析。 */
    private static long numericId(QueueRecord record) {
        try {
            return Long.parseLong(record.id());
        } catch (NumberFormatException e) {
            throw new IllegalStateException("PG Outbox 的位点必须是数字 id，实际收到：" + record.id(), e);
        }
    }

    @Override
    public QueueStats stats() {
        Long dead = sqlMapper.<Long>one("deadLetterCount", params());
        return sqlMapper.rows("pendingStats", params(), rs -> {
            Timestamp oldest = rs.getTimestamp("oldest");
            return new QueueStats(
                    rs.getLong("pending"),
                    dead == null ? 0L : dead,
                    oldest == null ? 0L : oldest.getTime());
        }).getFirst();
    }

    /** 单条查询（运维排查用）：按 event_id 看它还在不在队列里。 */
    public List<QueueRecord> find(String eventId) {
        return sqlMapper.rows("findPendingEvent", params("eventId", eventId), rs -> new QueueRecord(
                        rs.getString("id"),
                        AgentEventCodec.decode(rs.getString("payload")),
                        rs.getInt("attempts")));
    }

    private static Duration backoffFor(int attempt) {
        long seconds = (long) Math.min(MAX_BACKOFF.toSeconds(), Math.pow(2, Math.max(0, attempt - 1)));
        return Duration.ofSeconds(Math.max(1L, seconds));
    }

    private static String truncate(String reason) {
        if (reason == null) {
            return null;
        }
        return reason.length() <= 500 ? reason : reason.substring(0, 500);
    }
}
