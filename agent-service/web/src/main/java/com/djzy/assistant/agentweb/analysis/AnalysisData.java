package com.djzy.assistant.agentweb.analysis;

import com.djzy.assistant.agentweb.gateway.GatewayClient;
import com.djzy.assistant.agentweb.gateway.GatewayToolPlane;
import com.djzy.assistant.common.api.AnalysisTransfer;
import com.djzy.assistant.common.api.EndpointCallTiming;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import java.io.IOException;
import java.nio.file.Path;
import java.util.HashSet;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeoutException;

/** 网关负责身份和业务授权。响应正文只交给沙箱，模型只能看到来源信息和脚本摘要。 */
final class AnalysisData {
    static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final GatewayClient client;
    private final String token;
    private final ToolInvocationRequest request;
    private final long deadline;

    AnalysisData(GatewayClient client, String token, ToolInvocationRequest request, long deadline) {
        this.client = client;
        this.token = token;
        this.request = request;
        this.deadline = deadline;
    }

    record Batch(String directory, List<ObjectNode> datasets, Map<String, String> versions) {}
    private record Query(String endpoint, JsonNode args) {}

    Batch prepare(List<?> datasets, Map<String, String> viewed, Set<String> reservedNames,
                  AnalysisWorkspace workspace, String directory, Runnable checkOwner) throws Exception {
        Map<String, String> versions = new LinkedHashMap<>();
        Map<String, Query> plan = new LinkedHashMap<>();
        for (Object item : datasets) {
            if (!(item instanceof Map<?, ?> data) || !data.keySet().equals(Set.of("name", "endpointCode", "args"))
                    || !(data.get("name") instanceof String name) || !name.matches("[A-Za-z][A-Za-z0-9_]{0,47}")
                    || name.equals("manifest") || reservedNames.contains(name) || plan.containsKey(name)
                    || !(data.get("endpointCode") instanceof String endpoint)
                    || !(data.get("args") instanceof Map<?, ?> args)) throw new IllegalArgumentException();
            String version = viewed.get(endpoint);
            if (version == null) throw new IllegalArgumentException();
            versions.put(endpoint, version);
            plan.put(name, new Query(endpoint, JSON.valueToTree(args)));
        }
        Map<String, JsonNode> contracts = verify(versions);
        for (Query query : plan.values()) {
            validateArgs(query.args, contracts.get(query.endpoint).path("paramSchema"));
        }
        Map<Query, ObjectNode> cache = new HashMap<>();
        List<ObjectNode> inputs = new ArrayList<>();
        for (var entry : plan.entrySet()) {
            Query query = entry.getValue();
            JsonNode contract = contracts.get(query.endpoint);
            var result = cache.get(query);
            if (result == null) {
                result = fetch(query, contract, workspace, directory, cache.size() + 1, checkOwner);
                cache.put(query, result);
            }
            var input = result.deepCopy().put("name", entry.getKey()).put("format", "json");
            if (contract.has("resultSchema")) input.set("resultSchema", contract.get("resultSchema"));
            input.set("args", query.args);
            inputs.add(input);
        }
        return new Batch(directory, List.copyOf(inputs), Map.copyOf(versions));
    }

    static ObjectNode source(ObjectNode input) {
        var source = input.deepCopy();
        source.remove(List.of("path", "partPattern", "args", "format"));
        return source;
    }

    static void writeManifest(AnalysisWorkspace workspace, String directory, List<ObjectNode> datasets) throws IOException {
        try (var out = workspace.create(workspace.file(directory, "manifest.json"))) {
            JSON.writeValue(out, Map.of("datasets", datasets));
        }
    }

    // 只接受业务 DTO 声明的字段。身份、路由和调用上下文均由平台注入。
    private static void validateArgs(JsonNode value, JsonNode schema) {
        var type = schema.path("type");
        if (value.isObject() && allows(type, "object")) {
            var properties = schema.path("properties");
            value.fields().forEachRemaining(field -> validateArgs(field.getValue(), properties.path(field.getKey())));
        } else if (value.isArray() && allows(type, "array")) {
            for (var item : value) validateArgs(item, schema.path("items"));
        } else if (!(value.isTextual() && allows(type, "string") || value.isBoolean() && allows(type, "boolean")
                || value.isIntegralNumber() && allows(type, "integer") || value.isNumber() && allows(type, "number")
                || value.isNull() && allows(type, "null"))) throw new IllegalArgumentException();
    }

    private static boolean allows(JsonNode type, String expected) {
        if (type.isArray()) {
            for (var option : type) if (expected.equals(option.asText())) return true;
            return false;
        }
        return expected.equals(type.asText());
    }

    Map<String, JsonNode> verify(Map<String, String> versions) throws Exception {
        if (versions.isEmpty()) throw new SecurityException();
        Map<String, JsonNode> details = new HashMap<>();
        for (var entry : versions.entrySet()) {
            String code = entry.getKey();
            var contract = resolve(code);
            if (!entry.getValue().equals(contract.path("metadataVersion").asText())) throw new SecurityException();
            details.put(code, contract);
        }
        return details;
    }

    private JsonNode resolve(String code) throws Exception {
        var detail = JSON.readTree(post(GatewayToolPlane.DETAILS_PATH, Map.of("endpointCode", code)));
        if (!code.equals(detail.path("endpointCode").asText()) || !detail.path("write").isBoolean()
                || detail.get("write").asBoolean() || !detail.path("analysisSource").isBoolean()
                || !detail.get("analysisSource").booleanValue() || !detail.path("metadataVersion").asText().matches("[0-9a-f]{64}")
                || !detail.path("paramSchema").isObject() || detail.has("requiredSkillCode"))
            throw new SecurityException();
        return detail;
    }

    private ObjectNode fetch(Query query, JsonNode detail, AnalysisWorkspace workspace, String directory,
                             int index, Runnable checkOwner) throws Exception {
        var fields = detail.path("resultSchema").path("properties");
        String pageKey = pageField(fields);
        String cursorKey = pageField(detail.path("paramSchema").path("properties"));
        if ((pageKey == null) != (cursorKey == null) || cursorKey != null && query.args.hasNonNull(cursorKey))
            throw new IllegalArgumentException();
        ObjectNode args = query.args.deepCopy();
        var seen = new HashSet<String>();
        var source = JSON.createObjectNode().put("endpointCode", query.endpoint);
        String pattern = "d" + index + "-%06d.json";
        String snapshot = null;
        long count = 0;
        Long total = null;
        boolean counted = true;
        boolean truncated = false;
        int part = 0;
        JsonNode lastContext = null;
        do {
            String filename = String.format(java.util.Locale.ROOT, pattern, ++part);
            Path file = workspace.file(directory, filename);
            var fetched = fetchPart(query, detail, workspace, file, args, fields, pageKey, checkOwner);
            Metadata meta = fetched.metadata();
            if (part == 1) {
                source.put("requestId", fetched.requestId()).put("fetchedAt", Instant.now().toString()).put("path", directory + "/" + filename);
                if (!meta.context.isEmpty()) source.set("context", meta.context);
            } else if (!meta.context.equals(lastContext)) {
                source.withArray("contextChanges").addObject().put("fromPart", part).set("context", meta.context);
            }
            lastContext = meta.context;
            counted &= meta.rows >= 0;
            if (counted) count = Math.addExact(count, meta.rows);
            truncated |= meta.truncated;
            if (meta.total != null) {
                if (total != null && !total.equals(meta.total)) throw new Incomplete();
                total = meta.total;
            }
            if (pageKey == null) break;
            JsonNode page = meta.page;
            if (page == null || !page.path("snapshot").isTextual() || page.path("snapshot").asText().isBlank()
                    || !page.path("part").isIntegralNumber() || !page.path("part").canConvertToInt()
                    || page.path("part").intValue() != part || !page.path("complete").isBoolean()) throw new Incomplete();
            if (part == 1) snapshot = page.get("snapshot").textValue();
            if (!snapshot.equals(page.get("snapshot").textValue())) throw new Incomplete();
            if (page.get("complete").booleanValue()) {
                if (page.hasNonNull("nextCursor") || (counted && total != null && count != total)) throw new Incomplete();
                break;
            }
            String next = page.path("nextCursor").textValue();
            if (next == null || next.isBlank() || next.length() > 4096 || !seen.add(next)) throw new Incomplete();
            args.put(cursorKey, next);
        } while (true);
        if (counted) source.put("recordCount", count);
        if (total != null) source.put("total", total);
        if (truncated) source.put("truncated", true);
        return source.put("parts", part).put("partPattern", directory + "/" + pattern);
    }

    private record FetchedPart(String requestId, Metadata metadata) {}

    private FetchedPart fetchPart(Query query, JsonNode detail, AnalysisWorkspace workspace, Path file,
                                  ObjectNode args, JsonNode fields, String pageKey, Runnable checkOwner) throws Exception {
        for (int attempt = 1; ; attempt++) {
            checkOwner.run();
            var timeout = EndpointCallTiming.limit(client.defaultTimeout(), deadline);
            if (timeout.isZero() || Thread.currentThread().isInterrupted()) throw new TimeoutException();
            String call = "call-" + UUID.randomUUID();
            String body = JSON.writeValueAsString(Map.of("endpointCode", query.endpoint, "args", args,
                    "sessionId", request.sessionId(), "expectedMetadataVersion", detail.get("metadataVersion"),
                    "requestId", call, "deadlineEpochMs", deadline));
            try (var out = workspace.create(file);
                 var input = client.analysisPage(body, token, timeout, request.traceId(), out)) {
                return new FetchedPart(call, inspect(input, fields, pageKey, checkOwner));
            } catch (AnalysisTransfer.Retryable failure) {
                if (attempt == 3 || pageKey == null || Thread.currentThread().isInterrupted()
                        || failure.getSuppressed().length != 0) {
                    if (failure.getCause() instanceof java.net.http.HttpTimeoutException timedOut) throw timedOut;
                    throw failure;
                }
                workspace.discardPart(file);
                long delay = 200L * attempt;
                if (deadline - System.currentTimeMillis() <= delay) throw new TimeoutException();
                Thread.sleep(delay);
            }
        }
    }

    static final class Incomplete extends IOException {}

    private static String pageField(JsonNode fields) {
        String key = null;
        for (var it = fields.fields(); it.hasNext();) {
            var field = it.next();
            if (!field.getValue().path("x-analysis-page").asBoolean()) continue;
            if (key != null) throw new IllegalArgumentException();
            key = field.getKey();
        }
        return key;
    }

    private static final class Metadata {
        long rows = -1;
        Long total;
        boolean truncated;
        JsonNode page;
        final ObjectNode context = JSON.createObjectNode();
    }

    // 原文不经序列化。只读取声明的说明、传输协议和已有覆盖信息，不推断或验证业务含义。
    private Metadata inspect(java.io.InputStream input, JsonNode fields, String pageKey, Runnable checkOwner) throws Exception {
        var meta = new Metadata();
        try (var parser = JSON.getFactory().createParser(input)) {
            if (parser.nextToken() == null) throw new Incomplete();
            if (parser.currentToken() == JsonToken.START_OBJECT) {
                long nextCheck = System.currentTimeMillis() + 3000;
                var keys = new HashSet<String>();
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    String key = parser.currentName();
                    if (!keys.add(key)) throw new Incomplete();
                    var token = parser.nextToken();
                    if (key.equals(pageKey)) meta.page = metadata(parser);
                    else if (fields.path(key).path("x-analysis-context").asBoolean()) {
                        var value = metadata(parser);
                        if (value instanceof ObjectNode object) object.remove(List.of("service", "httpMethod", "httpPath", "requestId"));
                        meta.context.set(key, value);
                    } else if ("rows".equals(key) && token == JsonToken.START_ARRAY) {
                        meta.rows = 0;
                        while (parser.nextToken() != JsonToken.END_ARRAY) {
                            parser.skipChildren();
                            if (++meta.rows % 65536 == 0 && System.currentTimeMillis() >= nextCheck) {
                                if (System.currentTimeMillis() >= deadline) throw new TimeoutException();
                                checkOwner.run();
                                nextCheck = System.currentTimeMillis() + 3000;
                            }
                        }
                    } else if ("total".equals(key) && token == JsonToken.VALUE_NUMBER_INT) meta.total = parser.getLongValue();
                    else if ("truncated".equals(key) && token == JsonToken.VALUE_TRUE) meta.truncated = true;
                    else parser.skipChildren();
                }
            } else parser.skipChildren();
            if (parser.nextToken() != null) throw new Incomplete();
        }
        return meta;
    }

    private static JsonNode metadata(JsonParser parser) throws IOException {
        return JSON.reader().without(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).readTree(parser);
    }

    private String post(String path, Map<String, ?> body) throws Exception {
        var timeout = EndpointCallTiming.limit(client.defaultTimeout(), deadline);
        if (timeout.isZero() || Thread.currentThread().isInterrupted()) throw new TimeoutException();
        var response = client.postJson(path, JSON.writeValueAsString(body), token, timeout, request == null ? null : request.traceId());
        if (response.status() == 400) throw new IllegalArgumentException();
        if (!response.ok()) throw new SecurityException();
        return response.body();
    }
}
