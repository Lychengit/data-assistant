package com.djzy.assistant.gateway.core;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.InternalCallCodec;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.api.EndpointCallTiming;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.djzy.assistant.gateway.config.GatewayProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * G2 的 HTTP 实现：每次尝试**重新生成时间戳与 nonce 并重新签名**（§18.4.2 G2），
 * 绝不复用已消费的 nonce；写操作**绝不自动重试**。
 */
public final class HttpDownstreamClient implements DownstreamClient {

    private static final Logger log = LoggerFactory.getLogger(HttpDownstreamClient.class);

    private final ServiceRouter router;
    private final ServiceCredential credential;
    private final HttpClient client;
    private final int readRetries;
    private final Duration readTimeout;
    private final Duration writeTimeout;

    public HttpDownstreamClient(
            ServiceRouter router, ServiceCredential credential, GatewayProperties properties) {
        this(
                router,
                credential,
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build(),
                properties.getReadRetries(),
                properties.getReadTimeout(),
                properties.getWriteTimeout());
    }

    public HttpDownstreamClient(
            ServiceRouter router,
            ServiceCredential credential,
            HttpClient client,
            int readRetries,
            Duration readTimeout,
            Duration writeTimeout) {
        this.router = router;
        this.credential = credential;
        this.client = client;
        this.readRetries = Math.max(0, readRetries);
        this.readTimeout = readTimeout;
        this.writeTimeout = writeTimeout;
    }

    @Override
    // 使用网关核验过的目标和签名信封转发。重试规则以登记的接口读写属性为准。
    public DownstreamResponse send(ApiEnvelope<Map<String, Object>> envelope, ApiDescriptor descriptor) {
        return send(envelope, descriptor, 0);
    }

    @Override
    public DownstreamResponse send(ApiEnvelope<Map<String, Object>> envelope, ApiDescriptor descriptor, long deadlineEpochMs) {
        return stream(envelope, descriptor, deadlineEpochMs, null);
    }

    @Override
    public DownstreamResponse stream(ApiEnvelope<Map<String, Object>> envelope, ApiDescriptor descriptor,
                                     long deadlineEpochMs, java.io.OutputStream target) {
        String body;
        boolean write = descriptor.kind().isWrite();
        // Knowledge search calls a model and can take longer; retrying it may duplicate expensive work.
        boolean knowledgeSearch = !write && EndpointCallTiming.isKnowledgeSearch(descriptor.endpointCode());
        int attempts = target != null || write || knowledgeSearch ? 1 : readRetries + 1;
        Duration timeout = knowledgeSearch ? EndpointCallTiming.KNOWLEDGE_DOWNSTREAM_TIMEOUT : write ? writeTimeout : readTimeout;
        URI uri;
        String method = descriptor.httpMethod();
        try {
            body = InternalCallCodec.toJson(envelope);
            uri = router.uriFor(descriptor);
            if (!EndpointCatalogProtocol.supportsMethod(method)) throw new IllegalArgumentException("不支持的接口 HTTP 方法");
        } catch (RuntimeException e) {
            throw new DownstreamUnavailableException(false, "转发请求未生成", e, true);
        }

        DownstreamUnavailableException last = null;
        for (int attempt = 0; attempt < attempts; attempt++) {
            if (attempt > 0) {
                sleepQuietly(100L << (attempt - 1));
            }
            // 为网关保留整理回执的时间，重试也只能使用同一次调用的剩余预算。
            Duration attemptTimeout = EndpointCallTiming.limit(timeout, deadlineEpochMs > 0 ? deadlineEpochMs - 200 : 0);
            if (attemptTimeout.isZero()) {
                if (last != null) throw last;
                throw new DownstreamUnavailableException(true, "调用预算已耗尽", null, true);
            }
            try {
                Map<String, String> signature = ServiceSigner.sign(credential, method, uri.getPath(), Map.of(), body);
                HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                        .timeout(attemptTimeout)
                        .header("Content-Type", "application/json;charset=UTF-8")
                        .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
                signature.forEach(builder::header);
                if (target != null) {
                    long end = System.currentTimeMillis() + attemptTimeout.toMillis();
                    var response = client.send(builder.build(), HttpResponse.BodyHandlers.ofInputStream());
                    try (var input = response.body()) {
                        var result = new DownstreamResponse(response.statusCode(), "");
                        if (result.isSuccess()) {
                            com.djzy.assistant.common.api.AnalysisTransfer.forward(input, target,
                                    EndpointCallTiming.limit(attemptTimeout, end));
                        }
                        return result;
                    }
                }
                HttpResponse<String> response =
                        client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 500 && attempt < attempts - 1) {
                    last = new DownstreamUnavailableException(false, "下游 5xx：" + response.statusCode(), null);
                    log.warn("接口服务返回 {}，重试 {}/{}（route={}）",
                            response.statusCode(), attempt + 1, attempts, descriptor.route());
                    continue;
                }
                return new DownstreamResponse(response.statusCode(), response.body());
            } catch (java.net.http.HttpConnectTimeoutException e) {
                last = new DownstreamUnavailableException(true, "未建立接口服务连接", e, write);
            } catch (java.net.ConnectException | java.net.UnknownHostException e) {
                last = new DownstreamUnavailableException(false, "未建立接口服务连接", e, write);
            } catch (java.net.http.HttpTimeoutException e) {
                last = new DownstreamUnavailableException(true, "接口服务超时：" + uri, e);
            } catch (java.io.IOException e) {
                last = new DownstreamUnavailableException(false, "接口服务不可达：" + uri, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new DownstreamUnavailableException(false, "转发被中断：" + uri, e);
            }
        }
        throw last;
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
