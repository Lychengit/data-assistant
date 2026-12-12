package com.djzy.assistant.management.audit;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.api.ApiRoute;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * 审计查询的 JDBC 实现（**只读连接**，§18.4.6 / §20.4）。
 *
 * <p>三条口径写在 SQL 里而不是文档里：
 * <ul>
 *   <li>每个查询都带 {@code created_at >= ? AND created_at < ?}（左闭右开，§6.6；也为将来月分区裁剪留口子，§20.5）；
 *   <li>**不 JOIN 业务表、不套范围过滤**：审计记录不挂在业务对象树上；
 *   <li>全部 {@code ORDER BY created_at DESC, id DESC} + {@code LIMIT}，避免管理端一次拉爆内存。
 * </ul>
 */
public final class JdbcAuditQueryRepository implements AuditQueryRepository {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final SqlMapper sqlMapper;

    public JdbcAuditQueryRepository(DataSource dataSource) {
        this.sqlMapper = new SqlMapper(dataSource, JdbcAuditQueryRepository.class);
    }

    @Override
    public List<Map<String, Object>> dataAccess(
            AuditWindow window, String requestId, String userId, String httpPath, String outcome) {
        return dataAccess(window, requestId, null, userId, httpPath, outcome);
    }

    private List<Map<String, Object>> dataAccess(
            AuditWindow window, String requestId, String traceId, String userId, String httpPath, String outcome) {
        return sqlMapper.rows("dataAccess", params(
                "limit", window.limit(),
                "start", start(window),
                "end", end(window),
                "requestId", normalizedFilter(requestId, false),
                "traceId", traceId,
                "userId", normalizedFilter(userId, false),
                "httpPath", normalizedFilter(httpPath, false),
                "outcome", normalizedFilter(outcome, true)), rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("requestId", rs.getString("request_id"));
            row.put("traceId", rs.getString("trace_id"));
            row.put("callerKeyId", rs.getString("caller_key_id"));
            row.put("userId", rs.getString("user_id"));
            row.put("service", rs.getString("service"));
            row.put("httpMethod", rs.getString("http_method"));
            row.put("httpPath", rs.getString("http_path"));
            row.put("skillCode", rs.getString("skill_code"));
            row.put("scope", json(rs.getString("scope_snapshot")));
            row.put("outcome", rs.getString("outcome"));
            row.put("reason", rs.getString("reason"));
            row.put("rowCount", rs.getInt("row_count"));
            row.put("truncated", rs.getBoolean("truncated"));
            row.put("createdAt", instant(rs.getTimestamp("created_at")));
            return row;
        });
    }

    @Override
    public List<Map<String, Object>> permissionAudits(AuditWindow window, String traceId, String userId, String decision) {
        return permissionAudits(window, traceId, null, userId, decision);
    }

    private List<Map<String, Object>> permissionAudits(
            AuditWindow window, String traceId, String requestId, String userId, String decision) {
        return sqlMapper.rows("permissionAudits", params(
                "limit", window.limit(),
                "start", start(window),
                "end", end(window),
                "traceId", normalizedFilter(traceId, false),
                "requestId", requestId,
                "userId", normalizedFilter(userId, false),
                "decision", normalizedFilter(decision, true)), rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("traceId", rs.getString("trace_id"));
            row.put("userId", rs.getString("user_id"));
            row.put("requestId", rs.getString("request_id"));
            row.put("roleIds", json(rs.getString("role_ids")));
            row.put("toolName", rs.getString("tool_name"));
            row.put("decision", rs.getString("decision"));
            row.put("reason", rs.getString("reason"));
            row.put("scope", json(rs.getString("scope_snapshot")));
            row.put("createdAt", instant(rs.getTimestamp("created_at")));
            return row;
        });
    }

    @Override
    public List<Map<String, Object>> configAudits(AuditWindow window, String target, String who) {
        return sqlMapper.rows("configAudits", params(
                "limit", window.limit(),
                "start", start(window),
                "end", end(window),
                "target", normalizedFilter(target, false),
                "who", normalizedFilter(who, false)), rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("who", rs.getString("who"));
            row.put("target", rs.getString("target"));
            row.put("field", rs.getString("field"));
            row.put("before", json(rs.getString("before")));
            row.put("after", json(rs.getString("after")));
            row.put("requestId", rs.getString("request_id"));
            row.put("createdAt", instant(rs.getTimestamp("created_at")));
            return row;
        });
    }

    @Override
    public List<Map<String, Object>> auditReads(AuditWindow window, String who) {
        return sqlMapper.rows("auditReads", params(
                "limit", window.limit(),
                "start", start(window),
                "end", end(window),
                "who", normalizedFilter(who, false)), rs -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", rs.getLong("id"));
            row.put("who", rs.getString("who"));
            row.put("action", rs.getString("action"));
            row.put("params", json(rs.getString("params")));
            row.put("outcome", rs.getString("outcome"));
            row.put("rowCount", rs.getInt("row_count"));
            row.put("reason", rs.getString("reason"));
            row.put("createdAt", instant(rs.getTimestamp("created_at")));
            return row;
        });
    }

    @Override
    public Map<String, Object> trace(String requestId, String traceId, AuditWindow window) {
        Map<String, Object> chain = new LinkedHashMap<>();
        String selectedRequest = normalizedFilter(requestId, false);
        String selectedTrace = normalizedFilter(traceId, false);
        var traces = selectedRequest == null ? List.<String>of() : sqlMapper.rows("traceForRequest",
                params("requestId", selectedRequest, "start", start(window), "end", end(window)),
                row -> row.getString("trace_id"));
        boolean mismatch = selectedTrace != null && selectedRequest != null && !traces.contains(selectedTrace);
        if (selectedTrace == null && traces.size() == 1) selectedTrace = traces.getFirst();
        boolean search = !mismatch && (selectedRequest != null || selectedTrace != null);
        boolean hasRound = search && selectedTrace != null;
        chain.put("correlation", mismatch ? "unverified" : selectedRequest != null && hasRound ? "verified" : "partial");

        var access = search ? dataAccess(window, selectedRequest, selectedTrace, null, null, null) : List.<Map<String, Object>>of();
        var calls = hasRound ? toolCalls(selectedTrace, window) : List.<Map<String, Object>>of();
        chain.put("dataAccess", access);
        chain.put("permissionAudits", search ? permissionAudits(window, selectedTrace, selectedRequest, null, null) : List.of());
        chain.put("toolCalls", calls);
        chain.put("llmCalls", hasRound ? llmCalls(selectedTrace, window) : List.of());
        chain.put("steps", hasRound ? steps(selectedTrace, window) : List.of());
        chain.put("turns", hasRound ? turns(selectedTrace, window) : List.of());
        chain.put("mismatches", mismatches(calls, access));
        return chain;
    }

    private static List<Map<String, Object>> mismatches(List<Map<String, Object>> calls, List<Map<String, Object>> access) {
        List<Map<String, Object>> warnings = new ArrayList<>();
        for (var call : calls) {
            if ("missing_business_audit".equals(call.get("correlation"))) {
                warnings.add(Map.of("code", "AGENT_IFACE_CALL_WITHOUT_DATA_ACCESS_AUDIT",
                        "message", "本次医生接口已完成，当前时间窗内未找到对应的业务审计",
                        "requestId", call.get("requestId")));
            }
        }
        long denied = access.stream().filter(row -> !"ALLOW".equals(row.get("outcome"))).count();
        if (denied > 0) warnings.add(Map.of("code", "DATA_ACCESS_NOT_ALLOWED",
                "message", "本链路存在被拒或失败的数据访问", "count", denied));
        return warnings;
    }

    private static String callCorrelation(String requestId, String tool, String endpoint, String outcome,
            long businessAudits, long permissionAudits) {
        if (requestId == null) {
            return tool.startsWith(ApiRoute.TOOL_PREFIX) || "call_interface".equals(tool) ? "legacy_unlinked" : "local_tool";
        }
        if (businessAudits > 0) return "business_audit_found";
        if ("NOT_SENT".equals(outcome)) return "not_sent";
        if ("REJECTED".equals(outcome)) return "rejected";
        if ("UNKNOWN".equals(outcome)) return "outcome_unknown";
        // 当前医生服务负责数据访问审计。知识检索和定时计划没有承诺写这张业务审计表。
        if ("COMPLETED".equals(outcome) && endpoint != null && endpoint.startsWith("doctor."))
            return "missing_business_audit";
        return permissionAudits > 0 ? "gateway_audit_found" : "no_audit_found";
    }

    private List<Map<String, Object>> toolCalls(String traceId, AuditWindow window) {
        return sqlMapper.rows("toolCalls", params("traceId", traceId, "start", start(window), "end", end(window), "limit", window.limit()), rs -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("turnId", rs.getString("turn_id"));
                    row.put("toolName", rs.getString("tool_name"));
                    var requestId = rs.getString("endpoint_request_id");
                    var endpoint = rs.getString("endpoint_code");
                    var outcome = rs.getString("endpoint_outcome");
                    long businessAudits = rs.getLong("business_audits");
                    long permissionAudits = rs.getLong("permission_audits");
                    row.put("requestId", requestId);
                    row.put("endpointCode", endpoint);
                    row.put("endpointOutcome", outcome);
                    row.put("businessAudits", businessAudits);
                    row.put("permissionAudits", permissionAudits);
                    row.put("correlation", callCorrelation(requestId, rs.getString("tool_name"), endpoint, outcome,
                            businessAudits, permissionAudits));
                    row.put("args", json(rs.getString("args")));
                    row.put("resultSize", rs.getObject("result_size"));
                    row.put("status", rs.getString("status"));
                    row.put("error", rs.getString("error"));
                    row.put("latencyMs", rs.getObject("latency_ms"));
                    row.put("createdAt", instant(rs.getTimestamp("created_at")));
                    return row;
                });
    }

    private List<Map<String, Object>> llmCalls(String traceId, AuditWindow window) {
        return sqlMapper.rows("llmCalls", params("traceId", traceId, "start", start(window), "end", end(window), "limit", window.limit()), rs -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("turnId", rs.getString("turn_id"));
                    row.put("model", rs.getString("model"));
                    row.put("promptHash", rs.getString("prompt_hash"));
                    row.put("promptPreview", rs.getString("prompt_preview"));
                    row.put("responsePreview", rs.getString("response_preview"));
                    row.put("tokensIn", rs.getObject("tokens_in"));
                    row.put("tokensOut", rs.getObject("tokens_out"));
                    row.put("cost", rs.getBigDecimal("cost"));
                    row.put("latencyMs", rs.getObject("latency_ms"));
                    row.put("status", rs.getString("status"));
                    row.put("createdAt", instant(rs.getTimestamp("created_at")));
                    return row;
                });
    }

    private List<Map<String, Object>> steps(String traceId, AuditWindow window) {
        return sqlMapper.rows("steps", params("traceId", traceId, "start", start(window), "end", end(window), "limit", window.limit()), rs -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("turnId", rs.getString("turn_id"));
                    row.put("seq", rs.getLong("seq"));
                    row.put("type", rs.getString("type"));
                    row.put("content", rs.getString("content"));
                    row.put("toolName", rs.getString("tool_name"));
                    row.put("toolArgs", json(rs.getString("tool_args")));
                    row.put("toolResult", json(rs.getString("tool_result")));
                    row.put("createdAt", instant(rs.getTimestamp("created_at")));
                    return row;
                });
    }

    private List<Map<String, Object>> turns(String traceId, AuditWindow window) {
        return sqlMapper.rows("turns", params("traceId", traceId, "start", start(window), "end", end(window), "limit", window.limit()), rs -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("sessionId", rs.getString("session_id"));
                    row.put("turnId", rs.getString("turn_id"));
                    row.put("userInput", rs.getString("user_input"));
                    row.put("finalAnswer", rs.getString("final_answer"));
                    row.put("figures", json(rs.getString("figures_json")));
                    row.put("expressions", json(rs.getString("expressions_json")));
                    row.put("ledger", json(rs.getString("ledger_json")));
                    row.put("verifyResult", json(rs.getString("verify_result")));
                    row.put("latencyMs", rs.getObject("latency_ms"));
                    row.put("createdAt", instant(rs.getTimestamp("created_at")));
                    return row;
                });
    }

    @Override
    public Map<String, Object> overview(AuditWindow window) {
        Map<String, Object> overview = new LinkedHashMap<>();
        Map<String, Object> dataAccess = new LinkedHashMap<>();
        dataAccess.put("total", count("countDataAccess", window));
        dataAccess.put("allowed", count("countAllowedDataAccess", window));
        dataAccess.put("denied", count("countDeniedDataAccess", window));
        dataAccess.put("errors", count("countErroredDataAccess", window));
        dataAccess.put("truncated", count("countTruncatedDataAccess", window));
        overview.put("dataAccess", dataAccess);

        Map<String, Object> permission = new LinkedHashMap<>();
        permission.put("total", count("countPermissions", window));
        permission.put("denied", count("countDeniedPermissions", window));
        // 拦截数 = 判定拒绝 + 数据访问被拒（§18.4.6 M6）
        overview.put("permission", permission);
        overview.put("blocked", (Long) permission.get("denied") + (Long) dataAccess.get("denied"));

        Map<String, Object> llm = new LinkedHashMap<>();
        llm.put("calls", count("countLlmCalls", window));
        llm.put("failed", count("countFailedLlmCalls", window));
        llm.put("tokensIn", decimal("sumPromptTokens", window));
        llm.put("tokensOut", decimal("sumCompletionTokens", window));
        llm.put("cost", decimal("sumLlmCost", window));
        llm.put("usageSamples", sqlMapper.one("llmUsageSamples", params("start", start(window), "end", end(window))));
        List<Long> latencies = latencies("llmLatencies", window);
        llm.put("latencyP50Ms", percentile(latencies, 50));
        llm.put("latencyP95Ms", percentile(latencies, 95));
        overview.put("llm", llm);

        Map<String, Object> tools = new LinkedHashMap<>();
        tools.put("calls", count("countToolCalls", window));
        tools.put("failed", count("countFailedToolCalls", window));
        tools.put("ifaceCalls", count("countInterfaceToolCalls", window));
        overview.put("toolCalls", tools);

        Map<String, Object> configs = new LinkedHashMap<>();
        configs.put("changes", count("countConfigChanges", window));
        configs.put("auditReads", count("countAuditReads", window));
        overview.put("config", configs);

        // 跑偏信号（§10.4）：被拒访问、被截断、接口侧重试/失败的调用
        Map<String, Object> drift = new LinkedHashMap<>();
        drift.put("truncatedResults", dataAccess.get("truncated"));
        drift.put("deniedAccess", dataAccess.get("denied"));
        drift.put("failedToolCalls", tools.get("failed"));
        overview.put("driftSignals", drift);

        Map<String, Object> windowBody = new LinkedHashMap<>();
        windowBody.put("from", window.from().toString());
        windowBody.put("to", window.to().toString());
        overview.put("window", windowBody);
        return overview;
    }

    private long count(String statement, AuditWindow window) {
        Long value = sqlMapper.one(statement, params("start", start(window), "end", end(window)));
        return value == null ? 0L : value;
    }

    private java.math.BigDecimal decimal(String statement, AuditWindow window) {
        return sqlMapper.one(statement, params("start", start(window), "end", end(window)));
    }

    private List<Long> latencies(String statement, AuditWindow window) {
        // SQL 已过滤 NULL；这里只排序，分位用最近秩算（不依赖各库的百分位函数）
        List<Long> values = new ArrayList<>(
                sqlMapper.<Long>list(statement, params("start", start(window), "end", end(window))));
        values.sort(Comparator.naturalOrder());
        return values;
    }

    /** 分位用最近秩（nearest-rank）算，避免依赖各库不同的百分位函数。 */
    static long percentile(List<Long> sorted, int percent) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int index = (int) Math.ceil(percent / 100.0 * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }

    private static String normalizedFilter(String value, boolean caseInsensitive) {
        if (value == null || value.isBlank()) return null;
        String normalized = value.trim();
        return caseInsensitive ? normalized.toUpperCase(java.util.Locale.ROOT) : normalized;
    }

    private static Timestamp start(AuditWindow window) {
        return Timestamp.from(window.from());
    }

    private static Timestamp end(AuditWindow window) {
        return Timestamp.from(window.to());
    }

    private static String instant(Timestamp timestamp) {
        return timestamp == null ? null : timestamp.toInstant().toString();
    }

    /** JSON 列在 PG 里是 jsonb、在测试库是文本：能解析就返回结构，不能解析就原样返回，绝不失真。 */
    private static Object json(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return MAPPER.readValue(raw, Object.class);
        } catch (Exception e) {
            return raw;
        }
    }
}
