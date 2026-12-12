package com.djzy.assistant.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.gateway.core.InterfaceCatalogClient;
import com.djzy.assistant.gateway.core.InterfaceMetadata;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.beans.factory.annotation.Autowired;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "gateway.persistence=none",
        "gateway.allowed-callers.agent-service=" + GatewayTestSupport.AGENT_SECRET,
        "gateway.allowed-callers.management-service=" + GatewayTestSupport.MANAGEMENT_SECRET,
        "gateway.secrets.login-token=" + GatewayTestSupport.JWT_SECRET,
        "gateway.secrets.gateway=" + GatewayTestSupport.OUTBOUND_SECRET,
        "gateway.nonce-store=memory", "gateway.rate-limit-store=memory",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration"
})
@Import({GatewayTestSupport.Fakes.class, GatewayTestSupport.RecordingDownstream.class, EndpointCatalogSecurityTest.CatalogFake.class})
class EndpointCatalogSecurityTest {
    @LocalServerPort int port;
    @Autowired GatewayTestSupport.RecordingDownstreamClient downstream;
    @Autowired GatewayTestSupport.RecordingAuditWriter audit;
    @Autowired GatewayTestSupport.InMemoryConfirmStore confirmations;

    @TestConfiguration
    static class CatalogFake {
        @Bean @Primary InterfaceCatalogClient fakeCatalog() {
            return GatewayTestSupport.catalogFrom(ignored -> Map.of("doctor.performance", new InterfaceMetadata("doctor.performance", "医生绩效", "查询绩效",
                    List.of("查询绩效"), List.of(), GatewayTestSupport.SERVICE, "POST",
                    "/doctor/performance-v2", false, Map.of("type", "object"), "a".repeat(64)),
                    "report.export", new InterfaceMetadata("report.export", "导出报表", "导出",
                            List.of(), List.of(), GatewayTestSupport.SERVICE, "POST",
                            GatewayTestSupport.PATH_EXPORT, true, Map.of("type", "object"), "b".repeat(64))));
        }
    }

    @Test
    void 查询目录和详情仍要求服务签名_用户身份和接口授权() {
        String base = "http://localhost:" + port;
        String catalog = "/v1/permission/catalog";
        var noSignature = GatewayTestSupport.send(base, "GET", catalog, null,
                GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE), Map.of());
        assertEquals(401, noSignature.status());
        var noUser = GatewayTestSupport.signedGet(base, catalog, null);
        assertEquals(401, noUser.status());
        String attachmentPath = "/v1/permission/skill-definitions/attachment/resolve";
        String attachmentBody = "{\"skillCode\":\"skill_0123456789abcdef0123456789abcdef\"}";
        assertEquals(401, GatewayTestSupport.send(base, "POST", attachmentPath, attachmentBody,
                GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE), Map.of()).status());
        assertEquals(401, GatewayTestSupport.signedPost(base, attachmentPath, attachmentBody, null).status());
        var alice = GatewayTestSupport.signedGet(base, catalog, GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE));
        assertEquals(200, alice.status());
        assertTrue(alice.body().contains("doctor.performance"));
        assertFalse(alice.body().contains("paramSchema"));
        assertFalse(alice.body().contains("httpPath"));

        String path = "/v1/permission/endpoint/resolve";
        String body = "{\"endpointCode\":\"doctor.performance\"}";
        var allowed = GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE));
        assertEquals(200, allowed.status());
        assertTrue(allowed.body().contains("paramSchema"));
        var badOption = GatewayTestSupport.signedPost(base, path,
                "{\"endpointCode\":\"doctor.performance\",\"options\":{\"field\":\"unexpected\"}}",
                GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE));
        assertEquals(200, badOption.status());
        assertTrue(badOption.body().contains("paramSchema"));
        assertTrue(badOption.body().contains("optionsError"));
        var denied = GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB));
        assertEquals(404, denied.status());
    }

    @Test
    void 只读调用由代码解析可信路由_重新鉴权并以code记审计() {
        downstream.clear();
        audit.clear();
        String base = "http://localhost:" + port;
        String path = "/v1/gateway/endpoint-call";
        String body = "{\"endpointCode\":\"doctor.performance\",\"requestId\":\"r-code-1\","
                + "\"args\":{\"month\":\"2026-08\"}}";
        var accepted = GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE));
        assertEquals(200, accepted.status(), accepted.body());
        assertEquals(GatewayTestSupport.ALICE, downstream.lastCall().caller().userId());
        assertEquals("doctor.performance", downstream.lastCall().caller().endpointCode());
        assertEquals("a".repeat(64), downstream.lastCall().caller().metadataVersion());
        assertEquals("/doctor/performance-v2", downstream.lastDescriptor().httpPath());
        assertEquals(GatewayTestSupport.ID_PERFORMANCE, downstream.lastDescriptor().id());
        assertEquals("2026-08", downstream.lastCall().args().get("month"));
        assertEquals(1, downstream.calls().size());
        assertTrue(audit.lastFor("doctor.performance").isPresent());
        var denied = GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB));
        assertEquals(404, denied.status());
        assertEquals(1, downstream.calls().size());
        String write = "{\"endpointCode\":\"report.export\",\"requestId\":\"r-write\",\"args\":{}}";
        var writeDenied = GatewayTestSupport.signedPost(base, path, write, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB));
        assertEquals(403, writeDenied.status());
        assertEquals(1, downstream.calls().size());
    }

    @Test
    void 按编码写入须确认且只能执行一次() {
        downstream.clear();
        String base = "http://localhost:" + port;
        String path = "/v1/gateway/endpoint-call";
        String body = "{\"endpointCode\":\"report.export\",\"requestId\":\"r-write-ok\","
                + "\"sessionId\":\"s-1\",\"confirmId\":\"code-confirm\",\"args\":{}}";
        assertEquals(403, GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB)).status());
        confirmations.put("code-confirm", GatewayTestSupport.BOB);
        assertEquals(200, GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB)).status());
        assertEquals("report.export", downstream.lastCall().caller().endpointCode());
        assertEquals(403, GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB)).status());
        assertEquals(1, downstream.calls().size());
    }

    @Test
    void 无权用户不能消耗其他用户的确认() {
        downstream.clear();
        String base = "http://localhost:" + port;
        String path = "/v1/gateway/endpoint-call";
        String body = "{\"endpointCode\":\"report.export\",\"requestId\":\"r-cross-user\","
                + "\"sessionId\":\"s-1\",\"confirmId\":\"cross-user-confirm\",\"args\":{}}";
        confirmations.put("cross-user-confirm", GatewayTestSupport.BOB);
        assertEquals(404, GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.ALICE)).status());
        assertTrue(downstream.calls().isEmpty());
        assertEquals(200, GatewayTestSupport.signedPost(base, path, body, GatewayTestSupport.jwtFor(GatewayTestSupport.BOB)).status());
    }
}
