package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentstate.PlatformLiveTurnState;
import com.djzy.assistant.agentstate.PlatformLiveTurnStore;
import com.djzy.assistant.agentstate.PlatformSessionStore;
import com.djzy.assistant.agentstate.PlatformSessionState;
import com.djzy.assistant.agentstate.PlatformReplyTimes;
import com.djzy.assistant.agentstate.SessionOwnership;
import io.agentscope.core.journal.ThreadJournalStore;
import io.agentscope.core.state.AgentStateStore;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 会话列表从小档案生成。回放和模型回查共享同一份原生日志，读取前校验账号主键。 */
public final class SessionCatalog {
    private final SessionOwnership owners;
    private final SessionJournal journal;

    private static final Logger log = LoggerFactory.getLogger(SessionCatalog.class);

    private final AgentStateStore stateStore;
    private final PlatformSessionStore metaStore;
    private final PlatformLiveTurnStore liveTurnStore;

    public SessionCatalog(
            AgentStateStore stateStore, PlatformSessionStore metaStore, PlatformLiveTurnStore liveTurnStore,
            ThreadJournalStore journalStore, SessionOwnership owners) {
        this.owners = java.util.Objects.requireNonNull(owners);
        this.journal = new SessionJournal(journalStore);
        this.journal.importPending(owners, stateStore);
        this.stateStore = stateStore;
        this.metaStore = metaStore;
        this.liveTurnStore = liveTurnStore;
    }

    /** 建一个新会话：只生成会话号 + 落一条会话档案（可列表、可归档）；正文等用户提问时才产生。 */
    public String create(String userId) {
        String sessionId = UUID.randomUUID().toString();
        owners.register(userId, sessionId);
        metaStore.create(userId, sessionId, System.currentTimeMillis());
        return sessionId;
    }

    /** 会话必须同时满足账号主键归属和共享状态仍存在。 */
    public boolean exists(String userId, String sessionId) {
        return sessionId != null && userId != null && owners.owns(userId, sessionId) && stateStore.exists(userId, sessionId);
    }

    /** 历史会话：把会话状态投影成前端认的事件形状（不补「没跑完」的轮次时用这个）。 */
    public List<SessionTranscript.TurnSlice> history(String userId, String sessionId) {
        return history(userId, sessionId, null, SessionTranscript.Trailing.NONE);
    }

    /** Recovery must distinguish an unavailable state store from a round that was never saved. */
    public List<SessionTranscript.TurnSlice> persistedHistory(String userId, String sessionId) {
        return history(userId, sessionId);
    }

    /**
     * 历史会话，并补上「开始了但没跑完」的那一轮（T1-08 / T1-09）。
     *
     * <p>要不要补、补成什么样子，由调用方判断——它才拿得到跨副本的轮次闸门：
     * 标记还在但坑位空着 = 那台实例已经没了（中断）；标记还在且坑位占着 = 还在别的实例上跑（进行中）。
     */
    public List<SessionTranscript.TurnSlice> history(
            String userId,
            String sessionId,
            PlatformLiveTurnState live,
            SessionTranscript.Trailing trailing) {
        if (!owners.owns(userId, sessionId)) return List.of();
        return SessionTranscript.fromMessages(journal.messages(userId, sessionId), live, trailing,
                replyTimes(userId, sessionId));
    }

    /** 模型可见视图只保留用户提问与答复，不把工具、内部提示或摘要送进搜索。 */
    public List<SessionTranscript.VisibleMessage> visibleMessages(String userId, String sessionId) {
        if (!exists(userId, sessionId)) return List.of();
        return SessionTranscript.visibleMessages(journal.messages(userId, sessionId), replyTimes(userId, sessionId));
    }

    public void recordProactive(String userId, String sessionId, long atMs) {
        if (!exists(userId, sessionId)) throw new IllegalStateException("会话不可用");
        metaStore.recordProactive(userId, sessionId, atMs);
    }

    public List<String> summarySources(String userId, String sessionId, long seq) {
        if (!exists(userId, sessionId)) return List.of();
        return journal.summarySources(userId, sessionId, seq);
    }

    /** 计划撤销后，只有持有该会话的调用方可以收尾 SDK 的阻塞确认。 */
    public void rejectCancelled(String userId, String sessionId) {
        if (!exists(userId, sessionId)) throw new IllegalStateException("会话不可用");
        journal.rejectCancelled(userId, sessionId);
    }

    private java.util.Map<String, Long> replyTimes(String userId, String sessionId) {
        return stateStore.get(userId, sessionId, PlatformReplyTimes.KEY, PlatformReplyTimes.class)
                .map(PlatformReplyTimes::byTurn).orElseGet(java.util.Map::of);
    }

    /** 同一提问只登记一次首段发布时间，确认续跑复用原值。 */
    public long recordFirstReply(String userId, String sessionId, String messageTurnId, long atMs) {
        for (int attempt = 0; attempt < 5; attempt++) {
            var current = stateStore.getVersioned(userId, sessionId, PlatformReplyTimes.KEY, PlatformReplyTimes.class);
            var times = current.isPresent() ? current.value().byTurn() : java.util.Map.<String, Long>of();
            Long recorded = times.get(messageTurnId);
            if (recorded != null) return recorded;
            var updated = new java.util.LinkedHashMap<>(times);
            updated.put(messageTurnId, atMs);
            var value = new PlatformReplyTimes(updated);
            if (!stateStore.supportsVersioning()) {
                stateStore.save(userId, sessionId, PlatformReplyTimes.KEY, value);
                return atMs;
            }
            long expected = current.isPresent() ? current.version() : 0L;
            if (stateStore.saveIfVersion(userId, sessionId, PlatformReplyTimes.KEY, value, expected)
                    != AgentStateStore.UNVERSIONED) return atMs;
        }
        throw new IllegalStateException("会话回复时间正在更新");
    }

    public Optional<PlatformLiveTurnState> liveTurnStrict(String userId, String sessionId) {
        return liveTurnStore.load(userId, sessionId);
    }

    /** 状态库里「当前这一轮」的开始标记（T1-08），没有就返回空。 */
    public java.util.Optional<PlatformLiveTurnState> liveTurn(String userId, String sessionId) {
        try {
            return liveTurnStore.load(userId, sessionId);
        } catch (RuntimeException e) {
            // 与读会话正文同一个口径：读不出来只记日志，不要让它把整页历史变成 500
            log.warn("读取未完成轮次标记失败，按「没有未完成轮次」处理：sessionId={}", sessionId, e);
            return java.util.Optional.empty();
        }
    }

    /** 仅在账号主键关联的会话中读取元数据，按最后提问时刻倒序。 */
    public List<SessionSummary> list(String userId) {
        List<SessionSummary> summaries = new ArrayList<>();
        for (String sessionId : owners.sessions(userId)) {
            metaStore.load(userId, sessionId).ifPresent(meta -> summaries.add(SessionSummary.of(sessionId, meta)));
        }
        summaries.sort(Comparator.comparingLong(SessionSummary::lastActiveMs)
                .reversed()
                .thenComparing(SessionSummary::sessionId));
        return List.copyOf(summaries);
    }

    /** 归档 / 取消归档，返回更新后的那一行。 */
    public SessionSummary archive(String userId, String sessionId, boolean archived) {
        PlatformSessionState meta = metaStore.setArchived(userId, sessionId, archived, System.currentTimeMillis());
        return SessionSummary.of(sessionId, meta);
    }

    public SessionSummary rename(String userId, String sessionId, String title) {
        return SessionSummary.of(sessionId, metaStore.rename(userId, sessionId, title, System.currentTimeMillis()));
    }

    /**
     * 记一次「这个会话又有人问了一句」（列表要的三个数）。
     *
     * <p>由提问入口调用，写在**跑模型之前**：列表要的是「用户问了什么」，不是「模型答完了没有」。
     */
    public void recordQuestion(String userId, String sessionId, String question, long nowMs) {
        metaStore.recordQuestion(userId, sessionId, question, nowMs);
    }
}
