package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRoute;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.api.EndpointCatalogProtocol.FieldOptionsRequest;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** 按服务缓存签名获取的元数据；授权始终由调用方实时判定。 */
public final class HttpInterfaceCatalogClient implements InterfaceCatalogClient {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_DIRECTORIES = 256;
    private static final int MAX_DETAILS = 2048;
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);
    private final Map<URI, Cached> cache = new ConcurrentHashMap<>();
    private final Map<URI, CachedDetail> details = new ConcurrentHashMap<>();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final ServiceRouter router;
    private final ServiceCredential credential;

    public HttpInterfaceCatalogClient(ServiceRouter router, ServiceCredential credential) {
        this.router = router;
        this.credential = credential;
    }

    @Override
    public Map<String, Object> fieldOptions(ApiDescriptor route, FieldOptionsRequest input) {
        URI uri = router.fieldOptionsUriFor(route);
        try {
            String body = mapper.writeValueAsString(input);
            var request = HttpRequest.newBuilder(uri).timeout(READ_TIMEOUT).header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(credential, "POST", uri.getPath(), Map.of(), body).forEach(request::header);
            var response = fetch(request.build());
            if (response.statusCode() != 200) throw new IllegalStateException("字段选项暂不可用");
            return mapper.readValue(response.body(), new TypeReference<Map<String, Object>>() {});
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("字段选项读取中断", e);
        } catch (java.io.IOException e) {
            throw new IllegalStateException("字段选项暂不可用", e);
        }
    }

    @Override
    public InterfaceMetadata detail(ApiDescriptor route) {
        URI uri = router.detailsUriFor(route);
        CachedDetail old = details.get(uri);
        if (old != null && fresh(old.atNanos())) return old.item();
        try {
            var response = get(uri);
            // 204 说明该编码不存在。404 则说明下游缺少详情入口。
            if (response.statusCode() == 204) return null;
            if (response.statusCode() != 200) throw new IllegalStateException("接口详情暂不可用");
            InterfaceMetadata item = parse(route, mapper.readTree(response.body()), true);
            if (!route.endpointCode().equals(item.code())) throw new IllegalStateException("接口详情编码不一致");
            if (details.size() >= MAX_DETAILS && !details.containsKey(uri)) details.clear();
            details.put(uri, new CachedDetail(System.nanoTime(), item));
            return item;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("接口详情读取中断", e);
        } catch (java.io.IOException | RuntimeException e) {
            throw new IllegalStateException("接口详情暂不可用", e);
        }
    }

    @Override
    public Map<String, InterfaceMetadata> summaries(ApiDescriptor route) {
        URI uri = router.summariesUriFor(route);
        Cached old = cache.get(uri);
        if (old != null && fresh(old.atNanos())) return old.items();
        try {
            var response = get(uri);
            if (response.statusCode() != 200) throw new IllegalStateException("接口元数据不可用");
            var items = mapper.readTree(response.body());
            if (items == null || !items.isArray() || items.size() > 5000) throw new IllegalStateException("接口元数据数量非法");
            Map<String, InterfaceMetadata> byCode = new LinkedHashMap<>();
            var seen = new HashSet<String>();
            for (var node : items) {
                String code = node.path("code").asText();
                if (!seen.add(code)) {
                    byCode.remove(code);
                    continue;
                }
                try {
                    var item = parse(route, node, false);
                    byCode.put(item.code(), item);
                } catch (java.io.IOException | RuntimeException ignored) {
                    // 未通过校验的接口不会进入可用目录，其他接口仍可选择。
                }
            }
            Map<String, InterfaceMetadata> result = Map.copyOf(byCode);
            if (cache.size() >= MAX_DIRECTORIES && !cache.containsKey(uri)) cache.clear();
            cache.put(uri, new Cached(System.nanoTime(), result));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("接口元数据读取中断", e);
        } catch (java.io.IOException | RuntimeException e) {
            throw new IllegalStateException("接口元数据暂不可用", e);
        }
    }

    private InterfaceMetadata parse(ApiDescriptor route, com.fasterxml.jackson.databind.JsonNode node, boolean full)
            throws java.io.IOException {
        if (node == null || !node.isObject() || !node.path("write").isBoolean()
                || (node.has("analysisSource") && !node.path("analysisSource").isBoolean()))
            throw new IllegalStateException("接口元数据形态非法");
        var item = mapper.treeToValue(node, InterfaceMetadata.class);
        if (item.code() == null || !item.code().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                || !route.service().equals(item.service()) || item.name() == null || item.name().isBlank()
                || (full && item.paramSchema() == null) || item.metadataVersion() == null
                || !item.metadataVersion().matches("[a-f0-9]{64}") || !EndpointCatalogProtocol.supportsMethod(item.httpMethod())) {
            throw new IllegalStateException("接口元数据不合法");
        }
        new ApiRoute(item.service(), item.httpMethod(), item.httpPath());
        return item;
    }

    private HttpResponse<byte[]> get(URI uri) throws InterruptedException, java.io.IOException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(READ_TIMEOUT).GET();
        ServiceSigner.sign(credential, "GET", uri.getPath(), Map.of(), "").forEach(request::header);
        return fetch(request.build());
    }

    private static boolean fresh(long atNanos) {
        return System.nanoTime() - atNanos < TTL.toNanos();
    }

    private HttpResponse<byte[]> fetch(HttpRequest request) throws InterruptedException, java.io.IOException {
        var pending = http.sendAsync(request, ignored -> new BoundedBody());
        try {
            return pending.get(READ_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            pending.cancel(true);
            if (e instanceof InterruptedException interrupted) throw interrupted;
            throw new java.io.IOException("读取接口元数据超时", e);
        } catch (ExecutionException e) {
            throw new java.io.IOException("读取接口元数据失败", e.getCause());
        }
    }

    private static final class BoundedBody implements HttpResponse.BodySubscriber<byte[]> {
        private final HttpResponse.BodySubscriber<byte[]> delegate = HttpResponse.BodySubscribers.ofByteArray();
        private Flow.Subscription subscription;
        private long bytes;

        @Override public CompletionStage<byte[]> getBody() { return delegate.getBody(); }

        @Override
        public void onSubscribe(Flow.Subscription subscription) {
            this.subscription = subscription;
            delegate.onSubscribe(subscription);
        }

        @Override
        public void onNext(List<ByteBuffer> chunks) {
            for (ByteBuffer chunk : chunks) bytes += chunk.remaining();
            if (bytes > MAX_BYTES) {
                subscription.cancel();
                delegate.onError(new java.io.IOException("接口元数据超出大小上限"));
                return;
            }
            delegate.onNext(chunks);
        }

        @Override public void onError(Throwable error) { delegate.onError(error); }
        @Override public void onComplete() { delegate.onComplete(); }
    }

    private record Cached(long atNanos, Map<String, InterfaceMetadata> items) {}
    private record CachedDetail(long atNanos, InterfaceMetadata item) {}
}
