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
        server.createContext(EndpointCatalogProtocol.CATALOG_PATH, exchange -> {
            calls.incrementAndGet();
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name, values.get(0)));
            boolean valid = verifier.verify(headers, "GET", EndpointCatalogProtocol.CATALOG_PATH, Map.of(), "",
                    Instant.now().getEpochSecond()).verified();
            byte[] body = (valid ? "[{\"code\":\"doctor.list\",\"name\":\"医生名单\",\"summary\":\"查询\","
                    + "\"whenToUse\":[],\"whenNotToUse\":[],\"service\":\"interface-doctor\","
                    + "\"httpMethod\":\"POST\",\"httpPath\":\"/doctor/list\",\"write\":false,"
                    + "\"paramSchema\":{\"type\":\"object\"},\"resultSchema\":{\"type\":\"array\"},\"metadataVersion\":\"" + "a".repeat(64) + "\"}]" : "[]").getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(valid ? 200 : 401, body.length);
            try (var out = exchange.getResponseBody()) { out.write(body); }
        });
        server.start();
        try {
            var router = new ServiceRouter("http://127.0.0.1:" + server.getAddress().getPort());
            var client = new HttpInterfaceCatalogClient(router, new ServiceCredential("gateway", secret));
            var descriptor = new ApiDescriptor(7, "医生", "interface-doctor", "POST", "/doctor/list",
                    ApiKind.READ, "doctor", Map.of(), true, null, Map.of());
            assertEquals("doctor.list", client.snapshot(descriptor).get("doctor.list").code());
            assertEquals(Map.of("type", "array"), client.snapshot(descriptor).get("doctor.list").resultSchema());
            assertEquals("doctor.list", client.snapshot(descriptor).get("doctor.list").code());
            assertTrue(!client.snapshot(descriptor).containsKey("doctor.missing"));
            assertThrows(UnsupportedOperationException.class, () -> client.snapshot(descriptor).clear());
            var differentPath = new ApiDescriptor(8, "医生", "interface-doctor", "POST", "/another",
                    ApiKind.READ, "doctor", Map.of(), true, null, Map.of());
            assertEquals("doctor.list", client.snapshot(differentPath).get("doctor.list").code());
            assertEquals(1, calls.get());
            var bad = new HttpInterfaceCatalogClient(router, new ServiceCredential("gateway", "wrong"));
            assertThrows(IllegalStateException.class, () -> bad.snapshot(descriptor));
            assertTrue(calls.get() >= 2);
        } finally {
            server.stop(0);
        }
    }
}
