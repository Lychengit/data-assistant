package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentstate.PlatformTurnStore;
import com.djzy.assistant.agentstate.PlatformSessionStore;
import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.agentweb.scheduled.ScheduledTasks;
import io.agentscope.harness.agent.gateway.SessionTurnGate;
import io.agentscope.harness.agent.gateway.TurnBusyException;
import io.agentscope.harness.agent.gateway.TurnLease;
import io.agentscope.core.journal.ThreadJournalStore;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 主动消息服务；服务间入口负责验证调用方身份。 */
@Service
public final class ProactiveMessages {
    private static final Logger log = LoggerFactory.getLogger(ProactiveMessages.class);
    private final JdbcTemplate db;
    private final TransactionTemplate transaction;
    private final SessionCatalog catalog;
    private final SessionTurnGate gate;
    private final PlatformTurnStore turns;
    private final SessionJournal journal;
    private final SessionOwnership owners;
    private final PlatformSessionStore sessions;
    private final ObjectProvider<ScheduledTasks> scheduled;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "proactive-message-delivery");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean wakePending = new AtomicBoolean();
    private final java.util.Set<SessionKey> wakingSessions = ConcurrentHashMap.newKeySet();
    private record SessionKey(String userId, String sessionId) {}
    private static final class SelectionChanged extends RuntimeException {}

    public record Receipt(String messageId, String sessionId, String state, String reason) {}
    public static final class RequestConflictException extends IllegalArgumentException {
        public RequestConflictException() { super("请求编号已用于不同消息"); }
    }
    private record Message(long id, String messageId, String source, String requestId, long ownerId,
                           String login, String sessionId, String content, String state, long attempt, long createdAtMs) {}

    public ProactiveMessages(JdbcTemplate db, org.springframework.transaction.PlatformTransactionManager manager,
                             SessionCatalog catalog, SessionTurnGate gate, PlatformTurnStore turns,
                             ObjectProvider<ScheduledTasks> scheduled, PlatformSessionStore sessions,
                             ThreadJournalStore journalStore) {
        this.db = db;
        this.transaction = new TransactionTemplate(manager);
        this.catalog = catalog;
        this.gate = gate;
        this.turns = turns;
        this.scheduled = scheduled;
        this.sessions = sessions;
        var source = Objects.requireNonNull(db.getDataSource());
        this.journal = new SessionJournal(journalStore);
        this.owners = new SessionOwnership(source);
    }

    public Receipt sendToUser(String source, String requestId, String userId, String content) {
        return submit(source, requestId, userId, null, content);
    }

    public Receipt sendToSession(String source, String requestId, String userId, String sessionId, String content) {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("会话不能为空");
        return submit(source, requestId, userId, sessionId, content);
    }

    private Receipt submit(String source, String requestId, String userId, String sessionId, String content) {
        if (source == null || source.isBlank() || source.length() > 128 || requestId == null || requestId.isBlank()
                || requestId.length() > 128 || userId == null || userId.isBlank() || content == null || content.isBlank())
            throw new IllegalArgumentException("消息来源、请求编号、用户和内容不能为空");
        // 返回已接收之前必须完成提交，不能加入调用方可能回滚的外层事务。
        if (TransactionSynchronizationManager.isActualTransactionActive())
            throw new IllegalStateException("请在业务事务完成后提交主动消息");
        for (int retry = 0; retry < 5; retry++) {
            long priorCount = sessionId == null ? sessionCount(userId) : -1;
            String candidate = sessionId == null ? targetCandidate(userId) : sessionId;
            boolean explicitExists = sessionId == null || catalog.exists(userId, sessionId) || hasPendingSession(userId, sessionId);
            try {
                Receipt receipt = insert(source, requestId, userId, sessionId, content, candidate, priorCount, explicitExists);
                try { ensureSession(userId, receipt.sessionId(), System.currentTimeMillis()); }
                catch (RuntimeException e) { log.warn("会话档案暂未建成，将在投递时重试 sessionId={}", receipt.sessionId()); }
                wake();
                return receipt;
            } catch (SelectionChanged ignored) {
                // 并发创建了会话；在事务外重新选择，避免在事务中遍历全部会话。
            }
        }
        throw new IllegalStateException("会话列表正在变化，请重试");
    }

    private Receipt insert(String source, String requestId, String userId, String sessionId, String content,
                           String candidate, long priorCount, boolean explicitExists) {
        return transaction.execute(status -> {
            // 同一来源的请求串行化：重复提交不会再次选择会话或创建空会话。
            db.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 0)) IS NULL", Boolean.class,
                    source + "\n" + requestId);
            Message existing = find(source, requestId);
            if (existing != null) {
                if (!Objects.equals(existing.login(), userId) || !Objects.equals(existing.content(), content)
                        || (sessionId != null && !Objects.equals(existing.sessionId(), sessionId)))
                    throw new RequestConflictException();
                return receipt(existing);
            }
            Long ownerId;
            try {
                ownerId = db.queryForObject("SELECT id FROM sys_user WHERE username=? AND lower(status)='active'",
                        Long.class, userId);
            } catch (EmptyResultDataAccessException e) {
                throw new IllegalArgumentException("用户不存在或已停用");
            }
            // 消息之间按用户串行选择和登记；不持有用户行锁阻塞其他业务。
            db.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 1)) IS NULL", Boolean.class, userId);
            String target = candidate;
            if (sessionId == null && sessionCount(userId) != priorCount) throw new SelectionChanged();
            if (target == null) {
                target = UUID.randomUUID().toString();
                owners.register(userId, target);
            } else if (!explicitExists || !owners.owns(userId, target))
                throw new IllegalArgumentException("会话不存在或不属于目标用户");
            String messageId = UUID.randomUUID().toString();
            db.update("INSERT INTO agent_proactive_message(message_id,source,request_id,owner_user_id,session_id,content) "
                            + "VALUES(CAST(? AS uuid),?,?,?,?,?)", messageId, source, requestId, ownerId, target, content);
            return new Receipt(messageId, target, "waiting", null);
        });
    }

    private long sessionCount(String userId) {
        Long count = db.queryForObject("SELECT count(*) FROM agent_session_owner o JOIN sys_user u ON u.id=o.user_id "
                + "WHERE u.username=? AND u.status='active' AND NOT o.import_pending", Long.class, userId);
        return count == null ? 0 : count;
    }

    private String latest(String userId) {
        return catalog.list(userId).stream().filter(item -> !item.archived() && catalog.exists(userId, item.sessionId()))
                .map(SessionSummary::sessionId).findFirst().orElse(null);
    }

    private String targetCandidate(String userId) {
        String recent = latest(userId);
        if (recent != null) return recent;
        var pending = db.query("SELECT m.session_id FROM agent_proactive_message m JOIN sys_user u ON u.id=m.owner_user_id "
                        + "WHERE u.username=? AND u.status='active' AND m.state IN ('waiting','processing') ORDER BY m.id DESC LIMIT 1",
                (rs, n) -> rs.getString(1), userId);
        if (pending.isEmpty()) return null;
        String candidate = pending.getFirst();
        // 档案若已建成，重新按现有规则选择，避免自动投递到已归档会话。
        return catalog.exists(userId, candidate) ? latest(userId) : candidate;
    }

    private boolean hasPendingSession(String userId, String sessionId) {
        Boolean exists = db.queryForObject("SELECT EXISTS(SELECT 1 FROM agent_proactive_message m "
                        + "JOIN sys_user u ON u.id=m.owner_user_id WHERE u.username=? AND u.status='active' "
                        + "AND m.session_id=? AND m.state IN ('waiting','processing'))", Boolean.class, userId, sessionId);
        return Boolean.TRUE.equals(exists);
    }

    private void ensureSession(String userId, String sessionId, long atMs) {
        if (owners.owns(userId, sessionId) && !catalog.exists(userId, sessionId)) sessions.create(userId, sessionId, atMs);
    }

    private Message find(String source, String requestId) {
        var rows = db.query("SELECT m.id,m.message_id::text,m.source,m.request_id,m.owner_user_id,u.username,"
                        + "m.session_id,m.content,m.state,m.attempt,(extract(epoch from m.created_at)*1000)::bigint "
                        + "FROM agent_proactive_message m JOIN sys_user u ON u.id=m.owner_user_id WHERE m.source=? AND m.request_id=?",
                (rs, n) -> new Message(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                        rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getLong(10), rs.getLong(11)),
                source, requestId);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    public Receipt status(String source, String requestId) {
        Message message = find(source, requestId);
        return message == null ? null : receipt(message);
    }

    private Receipt receipt(Message m) {
        String reason = db.queryForObject("SELECT reason FROM agent_proactive_message WHERE id=?", String.class, m.id());
        return new Receipt(m.messageId(), m.sessionId(), "processing".equals(m.state()) ? "waiting" : m.state(), reason);
    }

    /** 推送只是加速，待投递记录和扫描负责重启及触发丢失。 */
    public void wake() {
        if (wakePending.compareAndSet(false, true)) {
            try {
                worker.execute(() -> {
                    try {
                        var sessions = List.copyOf(wakingSessions);
                        wakingSessions.removeAll(sessions);
                        for (var session : sessions) {
                            db.update("UPDATE agent_proactive_message SET available_at=clock_timestamp() WHERE state='waiting' "
                                            + "AND session_id=? AND owner_user_id=(SELECT id FROM sys_user WHERE username=?)",
                                    session.sessionId(), session.userId());
                        }
                        drain();
                    }
                    catch (RuntimeException e) { log.warn("主动消息投递暂不可用", e); }
                    finally {
                        wakePending.set(false);
                        if (!wakingSessions.isEmpty()) wake();
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                wakePending.set(false);
                log.warn("主动消息处理器已停止，将由其他节点或重启后的扫描处理");
            }
        }
    }

    /** 轮次结束时立即解除退避；失败时保留记录，由周期扫描继续处理。 */
    public void wakeSession(String userId, String sessionId) {
        // 唤醒可合并或丢弃，消息记录仍由扫描兜底；限制集合大小以免聊天高峰导致无限堆积。
        if (wakingSessions.size() < 1024) wakingSessions.add(new SessionKey(userId, sessionId));
        wake();
    }

    @Scheduled(initialDelay = 5000, fixedDelayString = "${agent-service.proactive-scan-ms:5000}")
    public void scan() { wake(); }

    private void drain() {
        for (int i = 0; i < 64; i++) {
            Message message = claim();
            if (message == null) return;
            deliver(message);
        }
    }

    private Message claim() {
        List<Message> rows = db.query("""
                UPDATE agent_proactive_message m SET state='processing',attempt=m.attempt+1,
                    lease_until=clock_timestamp()+interval '60 seconds',reason=NULL
                WHERE m.id=(SELECT q.id FROM agent_proactive_message q
                  WHERE ((q.state='waiting' AND q.available_at<=clock_timestamp())
                       OR (q.state='processing' AND q.lease_until<=clock_timestamp()))
                    AND NOT EXISTS (SELECT 1 FROM agent_proactive_message older
                      WHERE older.owner_user_id=q.owner_user_id AND older.session_id=q.session_id
                        AND older.id<q.id AND older.state IN ('waiting','processing'))
                  ORDER BY q.id LIMIT 1 FOR UPDATE OF q SKIP LOCKED)
                RETURNING m.id,m.message_id::text,m.source,m.request_id,m.owner_user_id,
                  (SELECT username FROM sys_user WHERE id=m.owner_user_id AND lower(status)='active'),
                  m.session_id,m.content,m.state,m.attempt,(extract(epoch from m.created_at)*1000)::bigint
                """, (rs, n) -> new Message(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getLong(5),
                rs.getString(6), rs.getString(7), rs.getString(8), rs.getString(9), rs.getLong(10), rs.getLong(11)));
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private void deliver(Message message) {
        if (message.login() == null) {
            defer(message, "目标用户不可用，等待恢复或核实", 30);
            return;
        }
        TurnLease lease;
        try {
            lease = gate.acquire(TurnGateKeys.of(message.login(), message.sessionId()));
        } catch (TurnBusyException e) {
            defer(message);
            return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            defer(message);
            return;
        }
        try {
            ensureSession(message.login(), message.sessionId(), message.createdAtMs());
            if (!catalog.exists(message.login(), message.sessionId())) {
                defer(message, "目标会话不可用，等待核实", 30);
                return;
            }
            ScheduledTasks tasks = scheduled.getIfAvailable();
            if (turns.load(message.login(), message.sessionId()).isPresent()
                    || (tasks != null && tasks.pending(message.login(), message.sessionId()) != null)) {
                defer(message);
                return;
            }
            List<Long> active = db.query("SELECT (extract(epoch from clock_timestamp())*1000)::bigint "
                            + "FROM agent_proactive_message WHERE id=? AND state='processing' AND attempt=? AND lease_until>clock_timestamp()",
                    (rs, n) -> rs.getLong(1), message.id(), message.attempt());
            if (active.isEmpty()) return;
            long deliveredAt = journal.appendProactive(message.login(), message.sessionId(), message.messageId(), message.source(),
                    message.content(), active.getFirst(), () -> eligible(message));
            catalog.recordProactive(message.login(), message.sessionId(), deliveredAt);
            update(message, "delivered", null);
        } catch (RuntimeException e) {
            // 无法确定日志提交是否成功时重试同一 messageId；下次持有原生日志写入权后核对完整历史。
            log.warn("主动消息本次未确认 messageId={} error={}", message.messageId(), e.getClass().getSimpleName());
            defer(message, "日志写入或会话状态尚未确认，系统将继续重试", 30);
        } finally {
            lease.close();
        }
    }

    private boolean eligible(Message message) {
        Boolean valid = db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM agent_proactive_message m
                  JOIN sys_user u ON u.id=m.owner_user_id
                  JOIN agent_session_owner o ON o.user_id=m.owner_user_id AND o.session_id=m.session_id
                  WHERE m.id=? AND m.attempt=? AND m.state='processing' AND m.lease_until>clock_timestamp()
                    AND u.username=? AND u.status='active' AND NOT o.import_pending)
                """, Boolean.class, message.id(), message.attempt(), message.login());
        return Boolean.TRUE.equals(valid);
    }

    private void defer(Message m) {
        defer(m, "会话正忙，等待当前操作完成", 5);
    }

    private void defer(Message m, String reason, int seconds) {
        db.update("UPDATE agent_proactive_message SET state='waiting',reason=?,available_at=clock_timestamp()+(? * interval '1 second'),"
                + "lease_until=NULL WHERE id=? AND attempt=? AND state='processing' AND lease_until>clock_timestamp()",
                reason, seconds, m.id(), m.attempt());
    }

    private void update(Message m, String state, String reason) {
        db.update("UPDATE agent_proactive_message SET state=?,reason=?,lease_until=NULL,"
                + "delivered_at=CASE WHEN ?='delivered' THEN clock_timestamp() ELSE NULL END "
                + "WHERE id=? AND attempt=? AND state='processing' AND lease_until>clock_timestamp()",
                state, reason, state, m.id(), m.attempt());
    }

    public long revision(String userId, String sessionId) {
        Long value = db.queryForObject("SELECT COALESCE(max(m.id),0) FROM agent_proactive_message m "
                + "JOIN sys_user u ON u.id=m.owner_user_id WHERE u.username=? AND m.session_id=? AND m.state='delivered'",
                Long.class, userId, sessionId);
        return value == null ? 0 : value;
    }

    public long userRevision(String userId) {
        Long value = db.queryForObject("SELECT count(*) FROM agent_proactive_message m JOIN sys_user u ON u.id=m.owner_user_id "
                + "WHERE u.username=? AND lower(u.status)='active' AND m.state='delivered'", Long.class, userId);
        return value == null ? 0 : value;
    }

    @PreDestroy public void close() { worker.shutdown(); }
}
