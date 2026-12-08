package com.djzy.assistant.management.service;

import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.io.InputStream;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** 原文访问授权由知识库服务根据当前用户与角色裁决。 */
@Service
public class KnowledgeSourceAccess {
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final ObjectMapper mapper;
    private final String base;
    private final String secret;
    public KnowledgeSourceAccess(ObjectMapper mapper,@Value("${management-service.knowledge-url}") String base,
            @Value("${management-service.knowledge-secret:}") String secret) {
        this.mapper=mapper; this.base=base.replaceAll("/+$", ""); this.secret=secret;
    }
    public boolean allowed(String user,String library) {
        if(secret==null || secret.isBlank()) throw new IllegalStateException("知识库来源授权服务未配置");
        String path="/knowledge/libraries";
        try {
            String body=mapper.writeValueAsString(Map.of("caller",Map.of("userId",user,"requestId",UUID.randomUUID().toString()),"args",Map.of()));
            var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type","application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(new ServiceCredential("management-service",secret),"POST",path,Map.of(),body).forEach(builder::header);
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new IllegalStateException("知识库来源授权服务不可用");
            var rows=mapper.readTree(response.body()).path("rows");
            if(!rows.isArray()) throw new IllegalStateException("知识库来源授权返回无效");
            for(var row:rows) if(library.equals(row.path("code").asText())) return true;
            return false;
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("知识库来源授权中断",e); }
        catch(java.io.IOException e) { throw new IllegalStateException("知识库来源授权服务不可用",e); }
    }

    public void deleteDocument(String library,UUID id) {
        if(secret==null || secret.isBlank()) throw new IllegalStateException("知识库内部服务未配置");
        String path="/internal/document-delete";
        try {
            String body=mapper.writeValueAsString(Map.of("library",library,"documentId",id.toString()));
            var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofMinutes(65))
                    .header("Content-Type","application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(new ServiceCredential("management-service",secret),"POST",path,Map.of(),body).forEach(builder::header);
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200 || !"deleted".equals(mapper.readTree(response.body()).path("status").asText()))
                throw new IllegalStateException("删除未完成，请查看资料状态后重试");
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("删除请求中断，请查看资料状态",e); }
        catch(java.io.IOException e) { throw new IllegalStateException("删除服务不可用，请查看资料状态后重试",e); }
    }

    public boolean activateVersion(String library,UUID id) {
        if(secret==null || secret.isBlank()) throw new IllegalStateException("知识库内部服务未配置");
        String path="/internal/document-version";
        try {
            String body=mapper.writeValueAsString(Map.of("library",library,"documentId",id.toString()));
            var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(8))
                    .header("Content-Type","application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(new ServiceCredential("management-service",secret),"POST",path,Map.of(),body).forEach(builder::header);
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new IllegalStateException("版本切换检查失败");
            var result=mapper.readTree(response.body()).path("activated");
            if(!result.isBoolean()) throw new IllegalStateException("版本切换检查返回无效");
            return result.asBoolean();
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("版本切换检查中断",e); }
        catch(java.io.IOException e) { throw new IllegalStateException("版本切换检查不可用",e); }
    }

    public void reprocessDocument(String library,UUID id,String kind) {
        if(secret==null || secret.isBlank()) throw new IllegalStateException("知识库内部服务未配置");
        String path="/internal/document-reprocess";
        try {
            String body=mapper.writeValueAsString(Map.of("library",library,"documentId",id.toString(),"kind",kind));
            var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofMinutes(65))
                    .header("Content-Type","application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
            ServiceSigner.sign(new ServiceCredential("management-service",secret),"POST",path,Map.of(),body).forEach(builder::header);
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()==409) throw new KnowledgeBusyException();
            if(response.statusCode()!=200 || !"accepted".equals(mapper.readTree(response.body()).path("status").asText()))
                throw new IllegalStateException("重新处理未完成，请查看状态后重试");
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException("重新处理请求中断，请查看状态",e); }
        catch(java.io.IOException e) { throw new IllegalStateException("重新处理服务不可用，请稍后重试",e); }
    }

    public com.fasterxml.jackson.databind.JsonNode scanDirectory(String library,UUID sourceId,long revision) {
        String path="/internal/directory/scan";
        try {
            String body=mapper.writeValueAsString(Map.of("library",library,"sourceId",sourceId.toString(),"revision",revision));
            var builder=signed(path,body,Duration.ofMinutes(2));
            var response=http.send(builder.build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200) throw new DirectorySourceException("目录不可访问或来源配置已变化，请检查路径并重新扫描");
            var entries=mapper.readTree(response.body()).path("entries");
            if(!entries.isArray()) throw new IllegalStateException("目录扫描结果无效");
            return entries;
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new DirectorySourceException("目录扫描中断",e); }
        catch(java.io.IOException e) { throw new DirectorySourceException("目录扫描服务不可用",e); }
    }
    public record DirectoryFile(InputStream stream,long sizeBytes,long modifiedMillis) implements AutoCloseable {
        @Override public void close() throws java.io.IOException { stream.close(); }
    }
    public DirectoryFile openDirectoryFile(String library,UUID sourceId,long revision,String relativePath) {
        String path="/internal/directory/read";
        try {
            String body=mapper.writeValueAsString(Map.of("library",library,"sourceId",sourceId.toString(),"revision",revision,"relativePath",relativePath));
            var response=http.send(signed(path,body,Duration.ofMinutes(65)).build(),HttpResponse.BodyHandlers.ofInputStream());
            if(response.statusCode()!=200) { response.body().close(); throw new DirectorySourceException("文件不可访问或来源配置已变化，请重新扫描"); }
            long size=response.headers().firstValueAsLong("Content-Length").orElse(-1);
            if(size<=0) { response.body().close(); throw new DirectorySourceException("空文件或文件大小不可用"); }
            var modified=response.headers().firstValueAsLong("X-Source-Modified-Millis");
            if(modified.isEmpty()) { response.body().close(); throw new DirectorySourceException("文件修改时间不可用，请重新扫描"); }
            return new DirectoryFile(response.body(),size,modified.getAsLong());
        } catch(InterruptedException e) { Thread.currentThread().interrupt(); throw new DirectorySourceException("读取目录文件中断",e); }
        catch(java.io.IOException e) { throw new DirectorySourceException("读取目录文件失败，请重新扫描",e); }
    }
    private HttpRequest.Builder signed(String path,String body,Duration timeout) {
        if(secret==null || secret.isBlank()) throw new IllegalStateException("知识库内部服务未配置");
        var builder=HttpRequest.newBuilder(URI.create(base+path)).timeout(timeout)
                .header("Content-Type","application/json; charset=utf-8").POST(HttpRequest.BodyPublishers.ofString(body));
        ServiceSigner.sign(new ServiceCredential("management-service",secret),"POST",path,Map.of(),body).forEach(builder::header);
        return builder;
    }
}
