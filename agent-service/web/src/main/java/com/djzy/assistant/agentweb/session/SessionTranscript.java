package com.djzy.assistant.agentweb.session;

import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ThinkingBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import com.djzy.assistant.agentstate.PlatformLiveTurnState;
import com.djzy.assistant.spi.AgentTurn;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.memory.compaction.ConversationCompactor;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 从原始消息生成聊天页事件和受控回查结果。压缩摘要只给模型作上下文，不能当成原话。 */
public final class SessionTranscript {

    /**
     * 「这一轮没跑完」的错误码与文案。
     *
     * <p>两条路都要用它：读历史时补一条中断记录（{@link #turns(AgentState, PlatformLiveTurnState)}），
     * 以及「跨实例等待」等到一半发现那一轮已经没人管了（{@code CrossInstanceTurnRelay}）。
     * 收在这里是为了两处说的是**同一句话**——同一个故障在历史里和实时流里说法不一致，
     * 用户会以为是两件事。
     */
    public static final String TURN_INTERRUPTED_CODE = "TURN_INTERRUPTED";

    public static final String TURN_INTERRUPTED_MESSAGE =
            "上一轮没有跑完（服务中断或超时），已经产出的问题保留在这里，请重新发送一次。";

    private SessionTranscript() {}

    /**
     * @param turnId 一轮的编号；前端拿它当列表 key，必须唯一
     * @param events 按 seq 升序的事件，形状与 SSE 一致（{@code {seq, name, data}}），
     *     因此前端可以直接喂给 {@code applyEvent}
     */
    public record TurnSlice(String turnId, List<StreamEventView> events) {}

    /** 一条事件的线上形态：与 SSE 的 {@code id:} / {@code event:} / {@code data:} 一一对应。 */
    public record StreamEventView(long seq, String name, Map<String, Object> data) {}

    /**
     * 历史末尾那一轮「开了头但还没跑完」的两种样子（T1-08 / T1-09）。
     *
     * <p>为什么要区分：同样是「没跑完」，对用户的意义完全不同——
     * **还在跑**的时候要多显示一个「进行中」的轮次（问题先亮出来，答案稍后接上），
     * **已经没人跑**的时候要给一句「没跑完，请重发」。混成一种，要么把正在跑的误报成失败，
     * 要么把已经断的挂成一个永远转圈的气泡。
     */
    public enum Trailing {
        /** 没有没跑完的轮次。 */
        NONE,
        /** 还在别的实例上跑：只显示问题，**不给**结束标记（前端据此接上去等结果）。 */
        RUNNING,
        /** 已经没人跑了（实例硬挂 / 超时）：给一条错误说明，并把这一轮闭合。 */
        INTERRUPTED
    }

    public record VisibleMessage(String messageId, String turnId, String role, String text, Long atMs,
                                 String scheduledRunId) {}

    static List<VisibleMessage> visibleMessages(List<Msg> messages, Map<String, Long> replyTimes) {
        List<VisibleMessage> result = new ArrayList<>();
        String turn = null;
        String scheduled = null;
        for (Msg message : messages) {
            if (ConversationCompactor.SUMMARY_MSG_NAME.equals(message.getName())) continue;
            if (isProactive(message)) {
                String proactiveTurn = "proactive-" + message.getId();
                Object at = message.getMetadata().get(SessionJournal.PROACTIVE_AT);
                result.add(new VisibleMessage(message.getId(), proactiveTurn, "assistant", message.getTextContent(),
                        at instanceof Number n ? n.longValue() : null, null));
                turn = null;
                scheduled = null;
                continue;
            }
            if (isNewQuestion(message)) {
                var meta = message.getMetadata();
                turn = meta.get(AgentTurn.ATTR_MESSAGE_TURN) instanceof String id ? id : message.getId();
                scheduled = meta.get(AgentTurn.ATTR_SCHEDULED_RUN) instanceof String run ? run : null;
                Long at = meta.get(AgentTurn.ATTR_QUESTION_AT) instanceof Number n ? n.longValue() : null;
                result.add(new VisibleMessage(message.getId(), turn, "user", questionOf(message), at, scheduled));
            } else if (turn != null && message.getRole() == MsgRole.ASSISTANT) {
                var reply = new StringBuilder();
                for (ContentBlock block : message.getContent()) {
                    if (block instanceof TextBlock text && text.getText() != null) reply.append(text.getText());
                }
                if (!reply.toString().isBlank()) result.add(new VisibleMessage(message.getId(), turn, "assistant",
                        reply.toString(), replyTimes.get(turn), scheduled));
            }
        }
        return List.copyOf(result);
    }

    /** 把整个会话的上下文切成「一轮一轮」。{@code state} 为空（新会话 / 已删）时返回空列表。 */
    public static List<TurnSlice> turns(AgentState state) {
        return turns(state, null, Trailing.NONE);
    }

    /** 根据平台正在执行的轮次标记，补齐尚未写入的提问或标明中断。 */
    public static List<TurnSlice> turns(AgentState state, PlatformLiveTurnState live, Trailing trailing) {
        return turns(state, live, trailing, Map.of());
    }

    public static List<TurnSlice> turns(AgentState state, PlatformLiveTurnState live, Trailing trailing,
                                        Map<String, Long> replyTimes) {
        return fromMessages(state == null ? List.of() : state.getContext(), live, trailing, replyTimes);
    }

    static List<TurnSlice> fromMessages(List<Msg> messages, PlatformLiveTurnState live, Trailing trailing,
                                        Map<String, Long> replyTimes) {
        List<TurnSlice> turns = new ArrayList<>();
        List<StreamEventView> events = null;
        String currentId = null;
        Long replyAtMs = null;
        boolean liveRecorded = false;
        for (Msg message : messages) {
            if (ConversationCompactor.SUMMARY_MSG_NAME.equals(message.getName())) continue;
            if (isProactive(message)) {
                if (events != null) {
                    if (liveRecorded && live != null && trailing != Trailing.NONE) {
                        if (trailing == Trailing.INTERRUPTED) {
                            push(events, "error", data("code", TURN_INTERRUPTED_CODE, "message", TURN_INTERRUPTED_MESSAGE));
                            turns.add(new TurnSlice(currentId, withDone(currentId, events)));
                        } else {
                            turns.add(new TurnSlice(currentId, List.copyOf(events)));
                        }
                        live = null;
                        trailing = Trailing.NONE;
                        liveRecorded = false;
                    } else turns.add(new TurnSlice(currentId, withDone(currentId, events)));
                }
                currentId = "proactive-" + message.getId();
                events = new ArrayList<>();
                emitMessage(events, message, message.getMetadata().get(SessionJournal.PROACTIVE_AT) instanceof Number n ? n.longValue() : null);
                turns.add(new TurnSlice(currentId, withDone(currentId, events)));
                events = null;
                currentId = null;
                continue;
            }
            if (isNewQuestion(message)) {
                if (events != null) {
                    turns.add(new TurnSlice(currentId, withDone(currentId, events)));
                }
                events = new ArrayList<>();
                var metadata = message.getMetadata();
                // 确认后会换执行轮次号，原始提问号保持不变，避免二次确认时重复展示提问。
                String pendingId = live == null ? null
                        : live.getMessageTurnId() == null ? live.getTurnId() : live.getMessageTurnId();
                liveRecorded = pendingId != null && pendingId.equals(metadata.get(AgentTurn.ATTR_MESSAGE_TURN));
                Object scheduled = metadata.get(AgentTurn.ATTR_SCHEDULED_RUN);
                currentId = scheduled instanceof String runId ? "scheduled-" + runId : turnId(turns.size());
                replyAtMs = metadata.get(AgentTurn.ATTR_MESSAGE_TURN) instanceof String id ? replyTimes.get(id) : null;
                push(events, "user", data("text", questionOf(message), "turnId", currentId,
                        "questionAtMs", metadata.get(AgentTurn.ATTR_QUESTION_AT)));
                continue;
            }
            if (events == null) {
                // 上下文不是从提问开始的（例如运行中途留下的片段）：照样要显示，别把它吞掉
                events = new ArrayList<>();
                currentId = turnId(turns.size());
                push(events, "user", Map.of("text", "", "turnId", currentId));
            }
            emitMessage(events, message, replyAtMs);
        }
        // 2.1 会在模型返回前保存提问。进行中的轮次以实时流补齐回答，避免重复提问或提前 done。
        if (events != null && !(liveRecorded && trailing != Trailing.NONE)) {
            turns.add(new TurnSlice(currentId, withDone(currentId, events)));
        }
        if (live != null && trailing != Trailing.NONE) {
            String turnId = liveRecorded ? currentId : turnId(turns.size());
            List<StreamEventView> pending = new ArrayList<>();
            String text = liveRecorded ? String.valueOf(events.getFirst().data().get("text"))
                    : live.getText() == null ? "" : live.getText();
            push(pending, "user", data("text", text, "turnId", turnId, "runtimeTurnId", live.getTurnId(),
                    "questionAtMs", live.getQuestionAtMs()));
            if (trailing == Trailing.INTERRUPTED) {
                if (liveRecorded) pending.addAll(events.subList(1, events.size()));
                push(pending, "error", data("code", TURN_INTERRUPTED_CODE, "message", TURN_INTERRUPTED_MESSAGE));
                turns.add(new TurnSlice(turnId, withDone(turnId, pending)));
            } else {
                // 还在跑：**不给 done**。前端看到「没有结束标记的轮次」就知道它还没完，
                // 会接着去接流等结果（ChatView.openSession），而不是把它当成一轮跑完的对话。
                turns.add(new TurnSlice(turnId, List.copyOf(pending)));
            }
        }
        return List.copyOf(turns);
    }

    /** 等待确认的轮次仍有效，用确认事件替换历史中的中断文案。 */
    public static List<TurnSlice> restoreConfirmation(List<TurnSlice> turns, PlatformLiveTurnState live, String id, String summary) {
        if (turns.isEmpty() || live == null) return turns;
        var last = turns.getLast();
        if (last.events().stream().noneMatch(event -> TURN_INTERRUPTED_CODE.equals(event.data().get("code"))))
            return turns;
        var events = new ArrayList<StreamEventView>();
        last.events().stream().filter(event -> !"done".equals(event.name()) && !"error".equals(event.name())).forEach(events::add);
        push(events, "confirm", Map.of("confirmId", id, "summary", summary));
        var result = new ArrayList<>(turns);
        result.set(result.size() - 1, new TurnSlice(last.turnId(), List.copyOf(events)));
        return List.copyOf(result);
    }

    /**
     * 这一条消息是不是「用户又问了新的一句」。
     *
     * <p>要排掉两类：HITL 确认续跑时平台自己补的那条（带确认结果的元数据），
     * 它属于**同一轮**回答的后半段；以及正文为空的脏消息。
     */
    static boolean isNewQuestion(Msg message) {
        return message.getRole() == MsgRole.USER
                && !message.getMetadata().containsKey(Msg.METADATA_CONFIRM_RESULTS)
                && !questionOf(message).isBlank();
    }

    private static boolean isProactive(Msg message) {
        return message.getRole() == MsgRole.ASSISTANT && message.getMetadata().get(SessionJournal.PROACTIVE_SOURCE) instanceof String;
    }

    /**
     * 用户那一句的正文。
     *
     * <p>只取**第一个文本块**：平台会把「本轮能力快照」作为第二个文本块附在提问之后送进模型
     * （见 {@code AgentscopeRuntimeAdapter#userMessage}），那是给模型看的提示、不是用户说的话，
     * 显示到气泡里就是数据污染。
     */
    static String questionOf(Msg message) {
        for (ContentBlock block : message.getContent()) {
            if (block instanceof TextBlock text) {
                return text.getText() == null ? "" : text.getText();
            }
        }
        return "";
    }

    private static void emitMessage(List<StreamEventView> events, Msg message, Long replyAtMs) {
        for (ContentBlock block : message.getContent()) {
            if (block instanceof ThinkingBlock thinking) {
                push(events, "step", data("type", "think", "reasoning", thinking.getThinking()));
            } else if (block instanceof TextBlock text && message.getRole() == MsgRole.ASSISTANT) {
                // 助手说的话就是答案正文：还原成一个整段的 token 事件（前端直接往上贴）
                push(events, "token", data("delta", text.getText(), "replyAtMs", replyAtMs));
            } else if (block instanceof ToolUseBlock use) {
                push(events, "tool", data(
                        "toolName", use.getName(),
                        "args", use.getInput() == null ? Map.of() : use.getInput(),
                        "phase", "start"));
            } else if (block instanceof ToolResultBlock result) {
                push(events, "tool", data(
                        "toolName", result.getName(),
                        "args", "",
                        "resultSize", outputLength(result),
                        "analysisArtifact", result.getMetadata() == null ? null : result.getMetadata().get("analysisArtifact"),
                        "analysisArtifacts", result.getMetadata() == null ? List.of() : result.getMetadata().getOrDefault("analysisArtifacts", List.of()),
                        "analysisFileFailures", result.getMetadata() == null ? List.of() : result.getMetadata().getOrDefault("analysisFileFailures", List.of()),
                        "knowledgeSources", result.getMetadata() == null ? List.of() : result.getMetadata().getOrDefault("knowledgeSources", List.of()),
                        "status", toolStatus(result),
                        "phase", "result"));
            }
        }
    }

    private static String toolStatus(ToolResultBlock result) {
        if (result.isSuspended()) return "suspended";
        var state = result.getState();
        // 历史已有结果块但状态不明确时，不能推断工具仍在运行。
        return state == null || state == ToolResultState.RUNNING ? "unknown"
                : state.name().toLowerCase(java.util.Locale.ROOT);
    }

    /** 用 UTF-8 字节计量当前可见工具正文。 */
    private static int outputLength(ToolResultBlock result) {
        int size = 0;
        for (ContentBlock output : result.getOutput()) {
            if (output instanceof TextBlock text && text.getText() != null) {
                size += text.getText().getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            }
        }
        return size;
    }

    private static String turnId(int index) {
        return "turn-" + index;
    }

    /** {@code seq} 在投影里就是「第几条」：只用来排序，和实时流的 seq 不是同一套编号（见 SessionCatalog 的说明）。 */
    private static void push(List<StreamEventView> events, String name, Map<String, Object> data) {
        events.add(new StreamEventView(events.size(), name, data));
    }

    /** 每轮都以 {@code done} 收尾：前端靠它把这轮标成「已结束」，否则气泡会一直转圈。 */
    private static List<StreamEventView> withDone(String turnId, List<StreamEventView> events) {
        List<StreamEventView> closed = new ArrayList<>(events);
        push(closed, "done", Map.of("turnId", turnId));
        return closed;
    }

    private static Map<String, Object> data(Object... pairs) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            if (pairs[i + 1] != null) map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
