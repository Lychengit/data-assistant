package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiRoute;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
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
    private static final int MAX_SERVICES = 128;
    private static final Duration TTL = Duration.ofSeconds(30);
    private static final Duration READ_TIMEOUT = Duration.ofSeconds(3);
    private static final TypeReference<List<InterfaceMetadata>> LIST = new TypeReference<>() {};
    private final Map<URI, Cached> cache = new ConcurrentHashMap<>();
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
    public Map<String, InterfaceMetadata> snapshot(ApiDescriptor serviceRoute) {
        URI uri = router.catalogUriFor(serviceRoute);
        Cached old = cache.get(uri);
        if (old != null && System.nanoTime() - old.atNanos < TTL.toNanos()) return old.items;
        try {
            Map<String, String> signed = ServiceSigner.sign(credential, "GET", uri.getPath(), Map.of(), "");
            HttpRequest.Builder request = HttpRequest.newBuilder(uri).timeout(READ_TIMEOUT).GET();
            signed.forEach(request::header);
            HttpResponse<byte[]> response = fetch(request.build());
            if (response.statusCode() != 200) throw new IllegalStateException("接口元数据不可用");
            List<InterfaceMetadata> items = mapper.readValue(new String(response.body(), StandardCharsets.UTF_8), LIST);
            if (items == null || items.size() > 5000) throw new IllegalStateException("接口元数据数量非法");
            Map<String, InterfaceMetadata> byCode = new LinkedHashMap<>();
            for (InterfaceMetadata item : items) {
                if (item == null || item.code() == null || !item.code().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
                        || !serviceRoute.service().equals(item.service()) || byCode.containsKey(item.code())
                        || item.name() == null || item.name().isBlank() || item.paramSchema() == null
                        || item.metadataVersion() == null || !item.metadataVersion().matches("[a-f0-9]{64}")
                        || !EndpointCatalogProtocol.supportsMethod(item.httpMethod())) {
                    throw new IllegalStateException("接口元数据不合法或编码重复");
                }
                new ApiRoute(item.service(), item.httpMethod(), item.httpPath());
                byCode.put(item.code(), item);
            }
            Map<String, InterfaceMetadata> result = Map.copyOf(byCode);
            if (cache.size() >= MAX_SERVICES && !cache.containsKey(uri)) cache.clear();
            cache.put(uri, new Cached(System.nanoTime(), result));
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("接口元数据读取中断", e);
        } catch (java.io.IOException | RuntimeException e) {
            throw new IllegalStateException("接口元数据暂不可用", e);
        }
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
}
