package com.djzy.assistant.agentweb.gateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.security.ServiceCredential;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

class SkillAttachmentReaderTest {
    private static final String CODE = "skill_0123456789abcdef0123456789abcdef";
    private static final String KEY = "skill-attachments/" + CODE + "/12345678-1234-1234-1234-123456789abc";

    @Test void 每次读取重新经过网关授权并读取对应版本附件() throws Exception {
        AtomicInteger status = new AtomicInteger(200);
        AtomicReference<String> response = new AtomicReference<>("{\"skillCode\":\"" + CODE
                + "\",\"revision\":2,\"name\":\"analysis.py\",\"objectKey\":\"" + KEY + "\"}");
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(SkillAttachmentReader.PATH, exchange -> {
            assertEquals("Bearer token", exchange.getRequestHeaders().getFirst("Authorization"));
            assertNotNull(exchange.getRequestHeaders().getFirst("X-Signature"));
            byte[] bytes = response.get().getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status.get(), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        try {
            ObjectStorage storage = mock(ObjectStorage.class);
            when(storage.openStream(KEY)).thenAnswer(ignored -> Optional.of(new ByteArrayInputStream("print(1)".getBytes(StandardCharsets.UTF_8))));
            var reader = new SkillAttachmentReader(new GatewayClient("http://127.0.0.1:" + server.getAddress().getPort(),
                    new ServiceCredential("agent-service", "test-secret"), Duration.ofSeconds(2), Duration.ofSeconds(5)), storage);
            var first = reader.read("token", CODE);
            assertEquals(2, first.revision());
            assertEquals("analysis.py", first.filename());
            assertArrayEquals("print(1)".getBytes(StandardCharsets.UTF_8), first.bytes());
            status.set(404);
            assertEquals(HttpStatus.NOT_FOUND, assertThrows(ApiException.class, () -> reader.read("token", CODE)).status());
            verify(storage, times(1)).openStream(KEY);
            status.set(200);
            response.set("{\"skillCode\":\"" + CODE + "\",\"revision\":3,\"name\":\"analysis.py\",\"objectKey\":\"../other\"}");
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ApiException.class, () -> reader.read("token", CODE)).status());
            verifyNoMoreInteractions(storage);
            String newer = "skill-attachments/" + CODE + "/87654321-1234-1234-1234-123456789abc";
            response.set("{\"skillCode\":\"" + CODE + "\",\"revision\":3,\"name\":\"new.py\",\"objectKey\":\"" + newer + "\"}");
            when(storage.openStream(newer)).thenAnswer(ignored -> Optional.of(new ByteArrayInputStream("print(2)".getBytes(StandardCharsets.UTF_8))));
            var second = reader.read("token", CODE);
            assertEquals(3, second.revision());
            assertArrayEquals("print(2)".getBytes(StandardCharsets.UTF_8), second.bytes());
            when(storage.openStream(newer)).thenReturn(Optional.empty());
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE, assertThrows(ApiException.class, () -> reader.read("token", CODE)).status());
        } finally {
            server.stop(0);
        }
    }
}
