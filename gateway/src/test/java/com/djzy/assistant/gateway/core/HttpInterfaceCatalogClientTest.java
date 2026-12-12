package com.djzy.assistant.gateway.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.security.InMemoryNonceStore;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.security.ServiceVerifier;
import com.djzy.assistant.common.security.StaticSecretResolver;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class HttpInterfaceCatalogClientTest {
    @Test
    void 签名获取并缓存服务元数据_调用方身份不进入缓存() throws Exception {
        String secret = "catalog-test-secret";
        var verifier = new ServiceVerifier(StaticSecretResolver.of(Map.of("gateway", secret)), new InMemoryNonceStore());
        AtomicInteger calls = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(EndpointCatalogProtocol.SUMMARIES_PATH, exchange -> {
            calls.incrementAndGet();
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, values.get(0)));
            boolean valid = verifier.verify(headers, "GET", EndpointCatalogProtocol.SUMMARIES_PATH, Map.of(), "",
                    Instant.now().getEpochSecond()).verified();
            byte[] body = (valid ? "[{\"code\":\"doctor.list\",\"name\":\"医生名单\",\"summary\":\"查询\","
                    + "\"whenToUse\":[],\"whenNotToUse\":[],\"service\":\"interface-doctor\","
                    + "\"httpMethod\":\"POST\",\"httpPath\":\"/doctor/list\",\"write\":false,"
                    + "\"metadataVersion\":\"" + "a".repeat(64) + "\"}]" : "[]").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(valid ? 200 : 401, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var router = new ServiceRouter("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new HttpInterfaceCatalogClient(router, new ServiceCredential("gateway", secret));
            var descriptor = new ApiDescriptor(7, "医生", "interface-doctor", "POST", "/doctor/list",
                    ApiKind.READ, true, "doctor.list");
            assertEquals("doctor.list", client.summaries(descriptor).get("doctor.list").code());
            assertTrue(!client.summaries(descriptor).containsKey("doctor.missing"));
            assertThrows(UnsupportedOperationException.class, () -> client.summaries(descriptor).clear());
            var differentPath = new ApiDescriptor(8, "医生", "interface-doctor", "POST", "/another",
                    ApiKind.READ, true, null);
            assertEquals("doctor.list", client.summaries(differentPath).get("doctor.list").code());
            assertEquals(1, calls.get());
            // 详情入口不可用时，已缓存的摘要不能代替详情。
            assertThrows(IllegalStateException.class, () -> client.detail(descriptor));
            assertEquals(1, calls.get());
            var bad = new HttpInterfaceCatalogClient(router, new ServiceCredential("gateway", "wrong"));
            assertThrows(IllegalStateException.class, () -> bad.summaries(descriptor));
            assertTrue(calls.get() >= 2);
        } finally {
            server.stop(0);
        }
    }
}
