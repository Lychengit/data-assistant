package com.djzy.assistant.agentweb.gateway;

import com.djzy.assistant.common.api.AnalysisTransfer;
import com.djzy.assistant.common.api.EndpointCallTiming;
import com.djzy.assistant.common.api.EndpointOutcome;
import com.djzy.assistant.common.web.RequestTracing;

import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.djzy.assistant.common.security.SignatureHeaders;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.net.ssl.SSLException;

/**
 * 服务 → 网关的签名 HTTP 通道（§19.7 / §20.1.2）。
 *
 * <p>签名由 {@link ServiceSigner} 生成（业务代码不得自行拼签名串），
 * 用户身份只以 {@code Authorization} 头透传——网关不接受调用方自带 userId / 角色 / 范围（§20.1.6-5）。
 */
public final class GatewayClient {

    private final String baseUrl;
    private final ServiceCredential credential;
    private final Duration readTimeout;
    private final HttpClient http;

    public GatewayClient(String baseUrl, ServiceCredential credential, Duration connectTimeout, Duration readTimeout) {
        this.baseUrl = trimTrailingSlash(baseUrl);
        this.credential = credential;
        this.readTimeout = readTimeout == null ? Duration.ofSeconds(5) : readTimeout;
        this.http = HttpClient.newBuilder()
                .connectTimeout(connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    public Response get(String path, String bearerToken) {
        return send("GET", path, Map.of(), null, bearerToken);
    }

    public Response postJson(String path, String jsonBody, String bearerToken) {
        return send("POST", path, Map.of(), jsonBody, bearerToken);
    }

    public Response postJson(String path, String jsonBody, String bearerToken, Duration timeout) {
        return postJson(path, jsonBody, bearerToken, timeout, null);
    }

    public Response postJson(String path, String jsonBody, String bearerToken, Duration timeout, String traceId) {
        return send("POST", path, Map.of(), jsonBody, bearerToken, timeout, traceId);
    }

    /**
     * @param path 不含 base 的请求路径（签名串里用的就是它）
     * @param jsonBody 请求体（null 表示无体）；签名覆盖它的 SHA-256
     */
    public Response send(
            String method,
            String path,
            Map<String, List<String>> query,
            String jsonBody,
            String bearerToken) {
        return send(method,path,query,jsonBody,bearerToken,readTimeout,null);
    }

    private Response send(String method, String path, Map<String, List<String>> query, String jsonBody,
            String bearerToken, Duration timeout, String traceId) {
        var request = signed(method, path, query, jsonBody, bearerToken, timeout, traceId);
        try {
            HttpResponse<String> response =
                    http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Response(response.statusCode(), response.body(),
                    EndpointOutcome.parse(response.headers().firstValue(EndpointOutcome.HEADER).orElse(null)));
        } catch (IOException e) {
            throw new GatewayUnavailableException(timeout.toMillis(), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayUnavailableException(timeout.toMillis(), e);
        }
    }

    public InputStream analysisPage(String jsonBody, String token, Duration timeout, String traceId,
                                    OutputStream file) throws IOException, InterruptedException {
        long end = System.currentTimeMillis() + timeout.toMillis();
        var request = signed("POST", GatewayToolPlane.ENDPOINT_CALL_PATH, Map.of("analysis", List.of("true")),
                jsonBody, token, timeout, traceId);
        HttpResponse<InputStream> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (SSLException e) {
            throw e;
        } catch (IOException e) {
            throw new AnalysisTransfer.Retryable(e);
        }
        try {
            return switch (response.statusCode()) {
                case 200 -> AnalysisTransfer.receive(response.body(), file,
                        EndpointCallTiming.limit(timeout, end));
                case 400 -> throw new IllegalArgumentException();
                case 401, 403, 404, 409 -> throw new SecurityException();
                case 408, 504 -> throw new AnalysisTransfer.Retryable(
                        new HttpTimeoutException("分析取数超时"));
                case 502, 503 -> throw new AnalysisTransfer.Retryable(
                        new IOException("分析网关暂时不可用"));
                default -> throw new IOException("分析取数未完成");
            };
        } catch (IOException | RuntimeException e) {
            try {
                response.body().close();
            } catch (IOException closeFailure) {
                e.addSuppressed(closeFailure);
            }
            throw e;
        }
    }

    private HttpRequest signed(String method, String path, Map<String, List<String>> query, String jsonBody,
                               String bearerToken, Duration timeout, String traceId) {
        String proof = null;
        if (bearerToken != null && bearerToken.startsWith("scheduled.")) {
            String[] parts = bearerToken.split("\\.", -1);
            if (parts.length != 4) throw new IllegalArgumentException("无效的定时轮次认证上下文");
            URI target = URI.create(baseUrl);
            if (!"https".equalsIgnoreCase(target.getScheme()) && !List.of("localhost", "127.0.0.1", "[::1]").contains(target.getHost()))
                throw new IllegalStateException("定时任务调用网关需要 HTTPS");
            query = new LinkedHashMap<>(query == null ? Map.of() : query);
            query.put("scheduledRun", List.of(parts[1]));
            query.put("scheduledAttempt", List.of(parts[2]));
            proof = parts[3];
        }
        String body = jsonBody == null ? "" : jsonBody;
        Map<String, String> headers = ServiceSigner.sign(credential, method, path, query, body);
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl + path + queryString(query)))
                .timeout(timeout)
                .header(SignatureHeaders.API_KEY, headers.get(SignatureHeaders.API_KEY))
                .header(SignatureHeaders.TIMESTAMP, headers.get(SignatureHeaders.TIMESTAMP))
                .header(SignatureHeaders.NONCE, headers.get(SignatureHeaders.NONCE))
                .header(SignatureHeaders.SIGNATURE, headers.get(SignatureHeaders.SIGNATURE))
                .header("Accept", "application/json");
        if (traceId != null && traceId.matches("[a-zA-Z0-9._-]{1,64}"))
            builder.header(RequestTracing.TRACE_HEADER, traceId);
        if (proof != null) {
            builder.header("Authorization", "Scheduled " + proof);
        } else if (bearerToken != null && !bearerToken.isBlank()) {
            builder.header("Authorization", "Bearer " + bearerToken);
        }
        if ("GET".equalsIgnoreCase(method)) {
            builder.GET();
        } else {
            builder.header("Content-Type", "application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        return builder.build();
    }

    private static String queryString(Map<String, List<String>> query) {
        if (query == null || query.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("?");
        query.forEach((key, values) -> {
            for (String value : values) {
                if (sb.length() > 1) {
                    sb.append('&');
                }
                sb.append(key).append('=').append(value);
            }
        });
        return sb.toString();
    }

    private static String trimTrailingSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    /** 网关应答（原样保留状态码与体，供工具层映射成统一结果）。 */
    public record Response(int status, String body, EndpointOutcome outcome) {
        public Response(int status, String body) { this(status, body, null); }
        public boolean ok() {
            return status >= 200 && status < 300;
        }
    }

    public java.time.Duration defaultTimeout() { return readTimeout; }

    /** 网关不可达 / 超时（§9.2 降级矩阵：LLM 与数据面故障都要给统一措辞，不静默失败）。 */
    public static final class GatewayUnavailableException extends RuntimeException {
        private final boolean timeout;

        public GatewayUnavailableException(long timeoutMs, Throwable cause) {
            super(cause);
            this.timeout = cause instanceof java.net.http.HttpTimeoutException
                    || (cause instanceof IOException && cause.getMessage() != null
                            && cause.getMessage().toLowerCase(java.util.Locale.ROOT).contains("timed out"));
        }

        public boolean isTimeout() {
            return timeout;
        }

        public boolean wasNotSent() {
            return getCause() instanceof java.net.http.HttpConnectTimeoutException
                    || getCause() instanceof java.net.ConnectException || getCause() instanceof java.net.UnknownHostException;
        }
    }
}
