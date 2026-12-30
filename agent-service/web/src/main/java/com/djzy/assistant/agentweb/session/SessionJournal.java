package com.djzy.assistant.agentweb.session;

import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.runtime.agentscope.AgentscopeRuntimeAdapter;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.agent.ThreadKey;
import io.agentscope.core.journal.JournalEvent;
import io.agentscope.core.journal.InvocationRecorder;
import io.agentscope.core.journal.ThreadInteractions;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.message.ToolCallState;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.tool.ToolResultMessageBuilder;
import io.agentscope.core.util.MessageUtils;
import com.djzy.assistant.spi.AgentTurn;
import io.agentscope.core.journal.ThreadHistory;
import io.agentscope.core.journal.ThreadJournal;
import io.agentscope.core.journal.ThreadJournalStore;
import io.agentscope.core.message.Msg;
import io.agentscope.core.state.AgentState;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.util.JsonUtils;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** 原生日志是唯一原文来源。模型的压缩上下文和搜索索引均不参与历史还原。 */
public final class SessionJournal {
    public static final String PROACTIVE_SOURCE = "platform.proactive.source";
    public static final String PROACTIVE_AT = "platform.proactive.at";
    private static final Set<String> MESSAGE_TYPES =
            Set.of("message/user", "message/assistant", "tool/result", "run/output");
    private final ThreadJournalStore store;

    // 轮询跨节点回复时只需校验日志序号。缓存按消息体量限额，不能因访问过大量会话而一直增长。
    private static final long CACHE_CHARS = 4_000_000;
    private final Map<ThreadKey, Snapshot> recentlyRead = new LinkedHashMap<>(16, 0.75f, true);
    private long cachedChars;
    private record Snapshot(long seq, List<Msg> messages, long chars) {}

    public SessionJournal(ThreadJournalStore store) {
        this.store = java.util.Objects.requireNonNull(store);
    }

    private static ThreadKey key(String username, String sessionId) {
        var context = context(username, sessionId);
        return new ThreadKey(username, AgentscopeRuntimeAdapter.AGENT_NAME, sessionId, context.getThreadId());
    }

    private static RuntimeContext context(String username, String sessionId) {
        return RuntimeContext.builder().userId(username).sessionId(sessionId).build();
    }

    private ThreadJournal open(String username, String sessionId) {
        return store.open(key(username, sessionId), context(username, sessionId));
    }

    /** 调用方须持有会话闸门，并在写入前复核领取资格和待确认状态。 */
    public long appendProactive(String username, String sessionId, String messageId, String source, String content,
                                long atMs, java.util.function.BooleanSupplier eligible) {
        var log = open(username, sessionId);
        var recorder = new InvocationRecorder(log, UUID.randomUUID().toString());
        try {
            // 压缩后的状态不能作为完整历史；持有写入权后检查原文，处理提交成功但响应丢失。
            var existing = ThreadHistory.transcript(log).messages().stream().filter(message -> messageId.equals(message.getId())).findFirst();
            if (existing.isPresent()) {
                Object at = existing.get().getMetadata().get(PROACTIVE_AT);
                if (!(at instanceof Number value)) throw new IllegalStateException("已有消息的投递时间不可用");
                return value.longValue();
            }
            var projection = recorder.initial();
            if (!projection.uncertainToolCalls().isEmpty() || !ThreadInteractions.pending(log).isEmpty()) {
                throw new IllegalStateException("会话存在未核实的工具调用或待处理确认");
            }
            AgentState state = projection.restore();
            if (state == null) {
                var context = context(username, sessionId);
                state = AgentState.builder().userId(username).sessionId(sessionId).threadId(context.getThreadId()).build();
            }
            var message = Msg.builder().id(messageId).name(AgentscopeRuntimeAdapter.AGENT_NAME)
                    .role(MsgRole.ASSISTANT).textContent("[平台消息，来源：" + source + "]\n" + content)
                    .metadata(Map.of(PROACTIVE_SOURCE, source, PROACTIVE_AT, atMs)).build();
            state.contextMutable().add(message);
            if (!eligible.getAsBoolean()) throw new IllegalStateException("消息领取或会话归属已失效");
            recorder.checkpointNow(state, "platform_proactive_message");
            return atMs;
        } finally {
            recorder.close();
        }
    }

    List<Msg> messages(String username, String sessionId) {
        var key = key(username, sessionId);
        var log = open(username, sessionId);
        Snapshot previous;
        synchronized (recentlyRead) {
            previous = recentlyRead.get(key);
        }
        long seq = log.head().seq();
        if (seq == 0) return List.of();
        if (previous != null && previous.seq() == seq) return previous.messages();
        if (previous == null || previous.seq() > seq) {
            var transcript = ThreadHistory.transcript(log);
            return remember(key, transcript.asOfSeq(), transcript.messages());
        }
        // beta2 的原生 transcript 每次从零扫描。对已经读过的会话，仅按同一规则消费新增消息。
        var messages = new LinkedHashMap<String, Msg>();
        for (var message : previous.messages()) messages.put(message.getId(), message);
        for (var event : log.scanMetadata(previous.seq(), seq)) {
            if (!MESSAGE_TYPES.contains(event.type())) continue;
            Object value = event.data().get("message");
            if (value == null) continue;
            Msg message = JsonUtils.getJsonCodec().convertValue(value, Msg.class);
            if ("run/output".equals(event.type())) messages.put(message.getId(), message);
            else messages.putIfAbsent(message.getId(), message);
        }
        return remember(key, seq, List.copyOf(messages.values()));
    }

    private List<Msg> remember(ThreadKey key, long seq, List<Msg> messages) {
        long chars = 1;
        for (var message : messages) {
            chars += JsonUtils.getJsonCodec().toJson(message).length();
            if (chars > CACHE_CHARS) return messages;
        }
        synchronized (recentlyRead) {
            var old = recentlyRead.get(key);
            if (old != null && old.seq() >= seq) return messages;
            recentlyRead.put(key, new Snapshot(seq, messages, chars));
            cachedChars += chars - (old == null ? 0 : old.chars());
            var it = recentlyRead.values().iterator();
            while (cachedChars > CACHE_CHARS || recentlyRead.size() > 32) {
                cachedChars -= it.next().chars();
                it.remove();
            }
        }
        return messages;
    }

    /** 在给定日志位置还原当时的摘要。相同文本可能复用摘要 ID，必须按事件先后逐次展开。 */
    List<String> summarySources(String username, String sessionId, long seq) {
        var log = open(username, sessionId);
        if (seq <= 0 || seq > log.head().seq()) return List.of();
        var summaries = new LinkedHashMap<String, List<String>>();
        List<String> current = List.of();
        for (var event : log.scanMetadata(0, seq)) {
            if (!"context/replaced".equals(event.type())) continue;
            Object raw = log.materialize(event).data().get("messages");
            if (!(raw instanceof List<?> contents)) continue;
            for (Object item : contents) {
                if (!(item instanceof Map<?, ?> msg)
                        || !ConversationCompactor.SUMMARY_MSG_NAME.equals(msg.get("name"))
                        || !(msg.get("id") instanceof String id)
                        || !(msg.get("metadata") instanceof Map<?, ?> meta)
                        || !(meta.get("context.covered_messages") instanceof List<?> ids)) continue;
                var sources = new LinkedHashSet<String>();
                for (Object reference : ids) {
                    if (!(reference instanceof String source)) return List.of();
                    if (summaries.containsKey(source)) sources.addAll(summaries.get(source));
                    else if (source.startsWith(ConversationCompactor.SUMMARY_MSG_NAME + ":")) return List.of();
                    else sources.add(source);
                }
                current = List.copyOf(sources);
                summaries.put(id, current);
                break;
            }
        }
        return current;
    }

    /**
     * 只收尾已撤销的定时任务，拒绝尚未执行的写操作。调用方必须先核对平台确认卡并领取会话。
     * 仅清理平台快照会让原生 ASKING 一直阻塞新提问。通过 SDK 在一次提交中保存拒绝结果和检查点，
     * 不启动新的模型轮次，不允许旧任务借本次请求执行工具。
     */
    void rejectCancelled(String username, String sessionId) {
        var log = open(username, sessionId);
        if (log.head().seq() == 0) return;
        var recorder = new InvocationRecorder(log, UUID.randomUUID().toString());
        try {
            var state = recorder.initial().restore();
            if (state == null) return;
            var messages = state.contextMutable();
            var pending = MessageUtils.pendingToolUseIds(messages);
            if (pending.isEmpty()) return;
            var question = MessageUtils.lastMessageByRole(messages, MsgRole.USER);
            var assistant = MessageUtils.lastAssistantMessage(messages);
            if (pending.size() != 1 || question == null || assistant == null
                    || !(question.getMetadata().get(AgentTurn.ATTR_SCHEDULED_RUN) instanceof String)
                    || !recorder.initial().uncertainToolCalls().isEmpty()) {
                throw new IllegalStateException("该轮次不是可撤销的定时确认");
            }
            ToolUseBlock call = assistant.getContentBlocks(ToolUseBlock.class).stream()
                    .filter(tool -> pending.contains(tool.getId()) && tool.getState() == ToolCallState.ASKING)
                    .findFirst().orElseThrow(() -> new IllegalStateException("待确认调用状态已变化"));
            var request = ThreadInteractions.pending(log).get(call.getId());
            if (request == null || !"confirmation".equals(request.data().get("kind"))) {
                throw new IllegalStateException("没有对应的定时确认记录");
            }
            var metadata = new LinkedHashMap<>(assistant.getMetadata());
            metadata.remove(Msg.METADATA_CONFIRM_REQUEST_REPLY_ID);
            MessageUtils.replaceLastMessageByRole(messages, MsgRole.ASSISTANT, assistant.withMetadata(metadata));
            String reason = "该定时任务已取消，待确认的操作未执行。";
            var denied = ToolResultBlock.text(reason).withIdAndName(call.getId(), call.getName())
                    .withState(ToolResultState.DENIED);
            messages.add(ToolResultMessageBuilder.buildToolResultMsg(denied, call, AgentscopeRuntimeAdapter.AGENT_NAME));
            recorder.checkpointedRecordNow(state, "scheduled_cancelled", "interaction/resolved", Map.of(
                    "requestId", call.getId(), "kind", "confirmation",
                    "result", new ConfirmResult(false, call, List.of(), reason)));
        } finally {
            recorder.close();
        }
    }

    /** 仅 V50 标记的存量会话需要导入。运行期只读原生日志，不回退到旧上下文。 */
    public void importPending(SessionOwnership owners, AgentStateStore states) {
        for (var batch = owners.pending(); !batch.isEmpty(); batch = owners.pending()) {
            for (var item : batch) {
                AgentState state = states.get(item.username(), item.sessionId(), "agent_state", AgentState.class)
                        .orElseThrow(() -> new IllegalStateException("待导入的会话状态不存在"));
                initialize(item.username(), item.sessionId(), state);
                owners.imported(item.sessionId());
            }
        }
    }

    /** 以原生初始化事件保存完整状态。写入成功而登记中断时，重启可根据日志头安全跳过。 */
    public void initialize(String username, String sessionId, AgentState state) {
        var log = open(username, sessionId);
        if (log.head().seq() > 0) return;
        var writer = log.acquire(UUID.randomUUID().toString(), Duration.ofMinutes(2));
        try {
            if (log.head().seq() > 0) return;
            var payload = Map.of("stateJson", state.toJson(), "coverage", "baseline_only");
            var event = new JournalEvent(JournalEvent.SCHEMA_VERSION, UUID.randomUUID().toString(), 1,
                    System.currentTimeMillis(), "state/initialized", null, null, true,
                    JsonUtils.getJsonCodec().toJson(payload));
            var facts = new ArrayList<JournalEvent>();
            facts.add(event);
            // 存量待确认还没有交互日志。只为当前仍挂起的 ASKING 登记请求，不执行任何工具。
            var pending = MessageUtils.pendingToolUseIds(state.getContext());
            var assistant = MessageUtils.lastAssistantMessage(state.getContext());
            if (!pending.isEmpty() && assistant != null) {
                for (var call : assistant.getContentBlocks(ToolUseBlock.class)) {
                    if (!pending.contains(call.getId()) || call.getState() != ToolCallState.ASKING) continue;
                    var request = Map.of("requestId", call.getId(), "kind", "confirmation", "call", call);
                    facts.add(new JournalEvent(JournalEvent.SCHEMA_VERSION, UUID.randomUUID().toString(),
                            facts.size() + 1L, System.currentTimeMillis(), "interaction/requested", null, null,
                            true, JsonUtils.getJsonCodec().toJson(request)));
                }
            }
            log.commit(writer, UUID.randomUUID().toString(), 0, facts);
        } finally {
            log.release(writer);
        }
    }
}
