package com.djzy.assistant.agentweb.scheduled;

import com.djzy.assistant.agentstate.PlatformLiveTurnState;
import com.djzy.assistant.agentweb.session.SessionTranscript.StreamEventView;
import com.djzy.assistant.agentweb.session.SessionTranscript.TurnSlice;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class ScheduledChatHistory {
    private static final List<String> CLOSED = List.of("failed", "cancelled", "timed_out", "outcome_unknown", "resolved");
    private static final ObjectMapper JSON = new ObjectMapper();

    private ScheduledChatHistory() {}

    public static boolean contains(List<TurnSlice> history, String runId) {
        return indexOf(history, key(runId)) >= 0;
    }

    public static boolean hasAnswer(List<TurnSlice> history, String runId) {
        for (TurnSlice slice : history) {
            if (!key(runId).equals(slice.turnId())) continue;
            boolean answer = false;
            for (StreamEventView event : slice.events()) {
                if ("tool".equals(event.name())) answer = false;
                if ("token".equals(event.name()) && !Objects.toString(event.data().get("delta"), "").isBlank()) answer = true;
            }
            return answer;
        }
        return false;
    }

    public static List<TurnSlice> project(List<TurnSlice> history, PlatformLiveTurnState live, List<Map<String, Object>> runs) {
        List<TurnSlice> turns = new ArrayList<>(history);
        for (var run : runs) {
            String id = key(run.get("id"));
            String state = Objects.toString(run.get("state"), "");
            boolean pending = "awaiting_confirmation".equals(state);
            if (pending && live != null && live.getTurnId().equals(run.get("turnId")) && !turns.isEmpty()) {
                var last = turns.getLast();
                if (last.events().stream().anyMatch(e -> "TURN_INTERRUPTED".equals(e.data().get("code")))) turns.removeLast();
            }
            int index = indexOf(turns, id);
            // 调度发布后才显示结果。框架先保存的正文在运行期间仍可能被重试替换。
            if (!pending && !"succeeded".equals(state) && !CLOSED.contains(state)) {
                if (index >= 0) turns.remove(index);
                continue;
            }
            if (index < 0 && !pending && !CLOSED.contains(state)) continue;
            List<StreamEventView> events = new ArrayList<>(index < 0 ? List.of() : turns.get(index).events());
            // 失权、取消或未完成的分析不能从已落盘的模型回复中提前交付。
            if (Boolean.TRUE.equals(run.get("dynamicAnalysis")) && !"succeeded".equals(state))
                events.removeIf(e -> !"user".equals(e.name()));
            events.removeIf(e -> "done".equals(e.name()));
            Map<String, Object> label = new java.util.LinkedHashMap<>(Map.of("name", run.get("name"),
                    "scheduledAt", run.get("scheduledAt"), "timezone", run.get("timezone")));
            if (run.get("skippedFrom") != null) label.put("skippedFrom", run.get("skippedFrom"));
            if (run.get("publishedAtMs") instanceof Number time) label.put("publishedAtMs", time.longValue());
            append(events, "scheduled", label);
            if (pending && run.get("confirmId") instanceof String confirmId) {
                append(events, "confirm", Map.of("confirmId", confirmId, "summary", Objects.toString(run.get("confirmSummary"), "")));
            } else if ("resolved".equals(state)) {
                append(events, "token", Map.of("delta", "\n" + run.get("reason")));
            } else if (CLOSED.contains(state)) {
                append(events, "error", Map.of("message", Objects.toString(run.get("reason"), "定时任务未完成"), "code", state));
            }
            if ("succeeded".equals(state) || CLOSED.contains(state)) {
                for (var artifact : artifacts(run.get("artifacts")))
                    append(events, "artifact", Map.of("name", artifact.get("name"),
                            "artifactId", artifact.get("id"), "scheduled", true));
                var failed = deliveryFailures(run.get("analysisDelivery"));
                if (!failed.isEmpty()) append(events, "file_failures", Map.of("files", failed));
            }
            if (!pending) append(events, "done", Map.of("turnId", id));
            TurnSlice projected = new TurnSlice(id, List.copyOf(events));
            if (index < 0) turns.add(projected);
            else turns.set(index, projected);
        }
        return List.copyOf(turns);
    }

    private static List<Map<String, String>> artifacts(Object value) {
        if (!(value instanceof String json)) return List.of();
        try {
            List<Map<String, String>> list = JSON.readValue(json, new TypeReference<>() {});
            if (list.stream().anyMatch(a -> a.get("id") == null || a.get("name") == null))
                throw new IllegalStateException("定时附件元数据不完整");
            return list;
        } catch (java.io.IOException e) {
            throw new IllegalStateException("定时附件元数据无效", e);
        }
    }

    private static List<Map<String, String>> deliveryFailures(Object value) {
        if (!(value instanceof String json)) return List.of();
        try {
            Map<String, Map<String, String>> files = JSON.readValue(json, new TypeReference<>() {});
            var failed = new ArrayList<Map<String, String>>();
            files.forEach((name, state) -> {
                if (state != null && !"success".equals(state.get("status")))
                    failed.add(Map.of("name", name, "message", Objects.toString(state.get("message"), "交付状态未确认")));
            });
            return List.copyOf(failed);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("定时附件状态无效", e);
        }
    }

    private static int indexOf(List<TurnSlice> turns, String id) {
        for (int i = turns.size() - 1; i >= 0; i--) if (id.equals(turns.get(i).turnId())) return i;
        return -1;
    }

    private static String key(Object id) { return "scheduled-" + id; }
    private static void append(List<StreamEventView> events, String name, Map<String, Object> data) {
        events.add(new StreamEventView(events.size(), name, data));
    }
}
