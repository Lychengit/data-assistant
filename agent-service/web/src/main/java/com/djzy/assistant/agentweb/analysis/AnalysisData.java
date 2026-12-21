package com.djzy.assistant.agentweb.analysis;

import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.gateway.GatewayToolPlane;
import com.djzy.assistant.common.api.EndpointCallTiming;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/** 仅接两个演示读源。身份、版本和权限都从网关取得，不把网关原始响应交给模型。 */
final class AnalysisData {
    static final Set<String> SOURCES = Set.of("doctor.list", "doctor.performance");
    static final String EXPORT = "doctor.export.upload";
    static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final GatewayClient client;
    private final String token;
    private final String skill;
    private final ToolInvocationRequest request;
    private final long deadline;

    AnalysisData(GatewayClient client, String token, String skill, ToolInvocationRequest request, long deadline) {
        this.skill = skill;
        this.client = client;
        this.token = token;
        this.request = request;
        this.deadline = deadline;
    }

    record Batch(Map<String, String> files, List<ObjectNode> sources, Map<String, String> versions) {}
    private record Query(String endpoint, JsonNode args) {}
    private record Response(String rows, ObjectNode source) {}

    Batch prepare(List<?> datasets, Map<String, String> viewed, boolean excel) throws Exception {
        Map<String, String> versions = new LinkedHashMap<>();
        Map<String, Query> plan = new LinkedHashMap<>();
        for (Object item : datasets) {
            if (!(item instanceof Map<?, ?> data) || !data.keySet().equals(Set.of("name", "endpointCode", "args"))
                    || !(data.get("name") instanceof String name) || !name.matches("[A-Za-z][A-Za-z0-9_]{0,47}")
                    || name.equals("manifest") || plan.containsKey(name)
                    || !(data.get("endpointCode") instanceof String endpoint) || !SOURCES.contains(endpoint)
                    || !(data.get("args") instanceof Map<?, ?> args)) throw new IllegalArgumentException();
            String version = viewed.get(endpoint);
            if (version == null) throw new IllegalArgumentException();
            versions.put(endpoint, version);
            plan.put(name, new Query(endpoint, JSON.valueToTree(args)));
        }
        Map<String, JsonNode> contracts = verify(versions, excel);
        // 参数范围以业务契约为准。拒绝额外字段和嵌套对象，禁止透传身份、路由或任意查询。
        for (Query query : plan.values()) {
            JsonNode properties = contracts.get(query.endpoint).path("paramSchema").path("properties");
            query.args.fields().forEachRemaining(entry -> {
                var schema = properties.path(entry.getKey());
                JsonNode value = entry.getValue();
                var type = schema.path("type");
                if (value.isArray() && allows(type, "array")) {
                    for (var v : value) if (!v.isTextual()) throw new IllegalArgumentException();
                } else if (!value.isTextual() || !allows(type, "string")) throw new IllegalArgumentException();
            });
        }
        Map<Query, Response> cache = new HashMap<>();
        Map<String, String> files = new LinkedHashMap<>();
        List<ObjectNode> sources = new ArrayList<>();
        var manifest = JSON.createArrayNode();
        int size = 0;
        for (var entry : plan.entrySet()) {
            String name = entry.getKey();
            Query query = entry.getValue();
            JsonNode contract = contracts.get(query.endpoint);
            Response result = cache.get(query);
            if (result == null) {
                result = fetch(query, contract);
                cache.put(query, result);
            }
            size += result.rows.getBytes(StandardCharsets.UTF_8).length;
            if (size > 24 * 1024 * 1024) throw new IllegalArgumentException();
            files.put(name, result.rows);
            var source = result.source.deepCopy().put("name", name);
            sources.add(source);
            var file = source.deepCopy().put("format", "json").put("path", "input/" + name + ".json");
            file.set("args", query.args);
            var fields = contract.at("/resultSchema/properties/rows/items/properties");
            if (fields.isObject()) {
                var selected = query.args.path("fields");
                if (selected.isArray() && !selected.isEmpty()) {
                    var projected = JSON.createObjectNode();
                    for (var column : selected) {
                        String key = column.asText();
                        if (fields.has(key)) projected.set(key, fields.get(key));
                    }
                    file.set("fields", projected);
                } else file.set("fields", fields);
            }
            manifest.add(file);
        }
        files.put("manifest", JSON.writeValueAsString(Map.of("datasets", manifest)));
        return new Batch(Map.copyOf(files), sources, Map.copyOf(versions));
    }

    // AgentSchemaGenerator 会将可选字段声明为 ["array", "null"] 等联合类型。
    private static boolean allows(JsonNode type, String expected) {
        if (type.isArray()) {
            for (var option : type) if (expected.equals(option.asText())) return true;
            return false;
        }
        return expected.equals(type.asText());
    }

    Map<String, JsonNode> verify(Map<String, String> versions, boolean excel) throws Exception {
        if (versions.isEmpty()) throw new SecurityException();
        Map<String, JsonNode> details = new HashMap<>();
        for (var entry : versions.entrySet()) {
            String code = entry.getKey();
            if (!SOURCES.contains(code)) throw new SecurityException();
            var contract = resolve(code, false);
            if (!entry.getValue().equals(contract.path("metadataVersion").asText())) throw new SecurityException();
            details.put(code, contract);
        }
        if (excel) resolve(EXPORT, true);
        return details;
    }

    private JsonNode resolve(String code, boolean write) throws Exception {
        var detail = post(GatewayToolPlane.DETAILS_PATH, Map.of("endpointCode", code));
        if (!code.equals(detail.path("endpointCode").asText()) || !detail.path("write").isBoolean()
                || detail.get("write").asBoolean() != write || !detail.path("metadataVersion").asText().matches("[0-9a-f]{64}")
                || !detail.path("paramSchema").isObject() || detail.has("requiredSkillCode"))
            throw new SecurityException();
        return detail;
    }

    private Response fetch(Query query, JsonNode detail) throws Exception {
        String call = "call-" + UUID.randomUUID();
        var result = post(GatewayToolPlane.ENDPOINT_CALL_PATH, Map.of(
                "endpointCode", query.endpoint, "skillCode", skill, "args", query.args, "sessionId", request.sessionId(),
                "expectedMetadataVersion", detail.get("metadataVersion"), "requestId", call,
                "deadlineEpochMs", deadline));
        var rows = result.path("rows");
        if (!rows.isArray()) throw new IllegalArgumentException();
        var source = JSON.createObjectNode().put("endpointCode", query.endpoint)
                .put("requestId", call).put("fetchedAt", Instant.now().toString()).put("recordCount", rows.size());
        if (result.path("total").isIntegralNumber()) source.set("total", result.get("total"));
        if (result.path("truncated").isBoolean()) source.set("truncated", result.get("truncated"));
        var provenance = result.path("provenance");
        for (String key : List.of("month", "metricKey", "metricName", "unit", "basis", "timeBasis", "valueRepresentation"))
            if (provenance.path(key).isTextual()) source.set(key, provenance.get(key));
        return new Response(JSON.writeValueAsString(rows), source);
    }

    private JsonNode post(String path, Map<String, ?> body) throws Exception {
        var timeout = EndpointCallTiming.limit(client.defaultTimeout(), deadline);
        if (timeout.isZero() || Thread.currentThread().isInterrupted()) throw new TimeoutException();
        var response = client.postJson(path, JSON.writeValueAsString(body), token, timeout, request.traceId());
        if (response.status() == 400) throw new IllegalArgumentException();
        if (!response.ok()) throw new SecurityException();
        return JSON.readTree(response.body());
    }
}
