package com.djzy.assistant.knowledge;

import javax.sql.DataSource;
import com.djzy.assistant.common.llm.ApiKeyCipher;
import com.djzy.assistant.common.persistence.JdbcLlmProviderStore;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/** Common signed transport and current model configuration for internal retrieval services. */
abstract class InternalModelClient {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper mapper;
    private final JdbcLlmProviderStore providers;
    private final String base,secret,service;

    protected InternalModelClient(ObjectMapper mapper,DataSource dataSource,String kek,String base,String secret,String service) {
        this.mapper=mapper;
        this.providers=new JdbcLlmProviderStore(dataSource,ApiKeyCipher.fromBase64OrUnconfigured(kek,"knowledge-service.llm-kek"));
        this.base=base.replaceAll("/+$", ""); this.secret=secret; this.service=service;
    }
    public boolean ready() {
        if(secret==null || secret.isBlank()) return false;
        try { return http.send(HttpRequest.newBuilder(URI.create(base+"/health")).timeout(Duration.ofSeconds(2)).GET().build(),HttpResponse.BodyHandlers.discarding()).statusCode()==200; }
        catch(InterruptedException e) { Thread.currentThread().interrupt(); return false; }
        catch(Exception e) { return false; }
    }
    public JsonNode invoke(String path,Map<String,Object> input,Duration timeout) {
        return invokeWithModel(path, input, timeout, true);
    }

    // 从共享配置取当前生效模型，在内部请求中传给索引或检索组件。
    protected JsonNode invokeWithModel(String path, Map<String,Object> input, Duration timeout, boolean modelRequired) {
        Map<String,Object> body;
        try {
            var model = providers.findEnabled().orElse(null);
            if (model == null && modelRequired) throw new RequestNotSent("未配置可用大模型，请配置后重试");
            body = new LinkedHashMap<>(input);
            if (model != null) {
                body.put("model",Map.of("name",model.model(),"base_url",model.baseUrl(),"api_key",model.apiKey()));
            }
        } catch (RequestNotSent e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RequestNotSent("无法读取大模型配置，请检查配置后重试", e);
        }
        return invokeWithoutModel(path, body, timeout);
    }

    // 组件状态查询与清理无需读取模型配置，模型停用也能核对任务进度。
    protected JsonNode invokeWithoutModel(String path, Map<String,Object> body, Duration timeout) {
        if (secret == null || secret.isBlank()) throw new RequestNotSent("未配置 " + service + " 内部服务密钥");
        HttpRequest request;
        try {
            String json=mapper.writeValueAsString(body);
            var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(timeout).header("Content-Type","application/json; charset=utf-8")
                    .POST(HttpRequest.BodyPublishers.ofString(json));
            ServiceSigner.sign(new ServiceCredential("knowledge-service",secret),"POST",path,Map.of(),json).forEach(builder::header);
            request = builder.build();
        } catch (java.io.IOException | RuntimeException e) {
            throw new RequestNotSent(service + " 请求准备失败，请检查服务配置后重试", e);
        }
        try {
            var response=http.send(request,HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new IllegalStateException(service + " 处理失败");
            return mapper.readTree(response.body());
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(service + " 调用中断",e); }
        catch(java.io.IOException e) { throw new IllegalStateException(service + " 服务不可用",e); }
    }

    /** The request has not been handed to the HTTP client. */
    static final class RequestNotSent extends IllegalStateException {
        RequestNotSent(String message) { super(message); }
        RequestNotSent(String message, Throwable cause) { super(message, cause); }
    }
}
