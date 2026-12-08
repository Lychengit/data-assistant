package com.djzy.assistant.gateway;

import static com.djzy.assistant.gateway.GatewayTestSupport.ALICE;
import static com.djzy.assistant.gateway.GatewayTestSupport.PATH_EXPORT;
import static com.djzy.assistant.gateway.GatewayTestSupport.PATH_LIST;
import static com.djzy.assistant.gateway.GatewayTestSupport.PATH_PERFORMANCE;
import static com.djzy.assistant.gateway.GatewayTestSupport.ROUTE_EXPORT;
import static com.djzy.assistant.gateway.GatewayTestSupport.ROUTE_PERFORMANCE;
import static com.djzy.assistant.gateway.GatewayTestSupport.BOB;
import static com.djzy.assistant.gateway.GatewayTestSupport.CAROL;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.permission.PermissionAuditEntry;
import com.djzy.assistant.common.permission.PermissionDecision;
import com.djzy.assistant.common.security.ServiceSigner;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;

/** 网关 G1 / G3 / G2 / G4 / G5 的端到端行为（§18.4.2 / §19.7 / §20.1 / §20.12）。 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "gateway.persistence=none",
            "gateway.allowed-callers.agent-service=" + GatewayTestSupport.AGENT_SECRET,
            "gateway.allowed-callers.management-service=" + GatewayTestSupport.MANAGEMENT_SECRET,
            "gateway.secrets.login-token=" + GatewayTestSupport.JWT_SECRET,
            "gateway.secrets.gateway=" + GatewayTestSupport.OUTBOUND_SECRET,
            "gateway.per-user-qps=100",
            "gateway.circuit-failure-threshold=100",
            // 单测不依赖外部 Redis：显式退回内存实现（生产默认是 redis）
            "gateway.nonce-store=memory",
            "gateway.rate-limit-store=memory",
            "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration"
        })
@Import({GatewayTestSupport.Fakes.class, GatewayTestSupport.RecordingDownstream.class, GatewayTestSupport.LegacyCatalogFake.class})
class GatewayDataControllerTest {

    private static final String CALL_PATH = "/v1/gateway/endpoint-call";
    private static final String CAPABILITIES_PATH = "/v1/permission/catalog";

    @LocalServerPort
    private int port;

    @Autowired
    private GatewayTestSupport.RecordingDownstreamClient downstream;

    @Autowired
    private GatewayTestSupport.RecordingAuditWriter auditWriter;

    @Autowired
    private GatewayTestSupport.InMemoryConfirmStore confirmStore;

    @Autowired
    private GatewayTestSupport.RecordingCatalog serviceCatalog;

    private String baseUrl;

    @BeforeEach
    void setUp() {
        baseUrl = "http://localhost:" + port;
        downstream.clear();
        auditWriter.clear();
        serviceCatalog.mismatch = false;
        serviceCatalog.unavailable = false;
        serviceCatalog.schemaOverride = null;
        serviceCatalog.version = "a".repeat(64);
    }

    /**
     * §0.3-3 / §20.1.4：验签失败的审计**一条不漏**。
     *
     * <p>这条是实测过真事故后补的：不带任何签名头的探测（最典型的扫描形态）会让审计快照里出现 null，
     * 而快照用 {@code Map.copyOf} 拷贝（拒绝 null）→ 整条审计抛 NPE，只落一条 ERROR 日志，
     * {@code permission_audit} 里一行都没有。401 回得没错，错的是「谁在扫」这件事没留下痕迹。
     */
    @Test
    void 缺签名头的探测也要留下审计() {
        GatewayTestSupport.HttpResult response = GatewayTestSupport.send(
                baseUrl, "GET", CAPABILITIES_PATH, null, GatewayTestSupport.jwtFor(ALICE), Map.of());

        assertEquals(401, response.status());
        assertEquals(1, auditWriter.entries().size());
        PermissionAuditEntry entry = auditWriter.entries().get(0);
        assertEquals(PermissionDecision.DENY, entry.decision());
        assertEquals("signature-verify", entry.toolName());
        // 缺的字段如实留成 null（探测者确实没给时间戳），而不是让整条审计写不进去
        assertTrue(entry.scopeSnapshot().containsKey("timestamp"));
        assertNull(entry.scopeSnapshot().get("timestamp"));
        assertNull(entry.scopeSnapshot().get("keyId"));
    }

    @Test
    void forwardsDerivedIdentityAndArgs() {
        String result = "{\"rows\":[{\"content\":\"" + "原文".repeat(50_000)
                + "\",\"sourceUrl\":\"/sources/sample\"}],\"rowCount\":1}";
        downstream.respondWith(result);
        String body = GatewayTestSupport.callBody(
                PATH_PERFORMANCE, "req-1", null, null, Map.of("month", "2026-08"));

        GatewayTestSupport.HttpResult response =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(ALICE));

        assertEquals(200, response.status());
        assertEquals(result, response.body());
        ApiEnvelope<Map<String, Object>> call = downstream.lastCall();
        // 身份由网关推导后塞进信封，调用方说了不算（§20.1.6-5）
        assertEquals(ALICE, call.caller().userId());
        assertEquals("req-1", call.caller().requestId());
        assertEquals("doctor.performance", call.caller().endpointCode());
        assertEquals("a".repeat(64), call.caller().metadataVersion());
        assertEquals("2026-08", call.args().get("month"));
        assertEquals(PermissionDecision.ALLOW, auditWriter.lastFor("doctor.performance").orElseThrow().decision());
    }

    @Test
    void rejectsCallWithoutSignature() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-2", null, null, Map.of());

        GatewayTestSupport.HttpResult response = GatewayTestSupport.send(baseUrl, "POST", CALL_PATH, body, null, Map.of());

        assertEquals(401, response.status());
        assertTrue(response.body().contains(UnifiedErrors.UNAUTHORIZED));
        assertTrue(downstream.calls().isEmpty());
    }

    @Test
    void rejectsTamperedBody() {
        String signedBody = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-3", null, null, Map.of());
        String tamperedBody = GatewayTestSupport.callBody(PATH_LIST, "req-3", null, null, Map.of());
        Map<String, String> signature =
                ServiceSigner.sign(GatewayTestSupport.AGENT, "POST", CALL_PATH, Map.of(), signedBody);

        GatewayTestSupport.HttpResult response =
                GatewayTestSupport.send(baseUrl, "POST", CALL_PATH, tamperedBody, GatewayTestSupport.jwtFor(ALICE), signature);

        assertEquals(401, response.status());
        assertTrue(downstream.calls().isEmpty());
    }

    @Test
    void rejectsReplayedNonce() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-4", null, null, Map.of());
        String nonce = ServiceSigner.newNonce();
        long now = Instant.now().getEpochSecond();
        String jwt = GatewayTestSupport.jwtFor(ALICE);

        GatewayTestSupport.HttpResult first =
                GatewayTestSupport.signedPostWith(baseUrl, CALL_PATH, body, jwt, now, nonce);
        GatewayTestSupport.HttpResult second =
                GatewayTestSupport.signedPostWith(baseUrl, CALL_PATH, body, jwt, now, nonce);

        assertEquals(200, first.status());
        assertEquals(401, second.status());
        assertEquals(1, downstream.calls().size());
    }

    @Test
    void rejectsExpiredTimestamp() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-5", null, null, Map.of());

        GatewayTestSupport.HttpResult response = GatewayTestSupport.signedPostWith(
                baseUrl,
                CALL_PATH,
                body,
                GatewayTestSupport.jwtFor(ALICE),
                Instant.now().getEpochSecond() - 600,
                ServiceSigner.newNonce());

        assertEquals(401, response.status());
        assertTrue(downstream.calls().isEmpty());
    }

    @Test
    void deniesWhenApiNotInUnion() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-6", null, null, Map.of());

        GatewayTestSupport.HttpResult response =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(BOB));

        assertEquals(404, response.status());
        assertTrue(downstream.calls().isEmpty());
        assertEquals(
                "ENDPOINT_NOT_FOUND_OR_FORBIDDEN",
                auditWriter.lastFor("doctor.performance").orElseThrow().reason());
    }

    @Test
    void rejectsDisabledUser() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-7", null, null, Map.of());

        GatewayTestSupport.HttpResult response =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(CAROL));

        assertEquals(401, response.status());
        assertTrue(downstream.calls().isEmpty());
    }

    @Test
    void rejectsUnknownApi() {
        String body = GatewayTestSupport.callBody("/not/registered", "req-8", null, null, Map.of());

        GatewayTestSupport.HttpResult response =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(ALICE));

        assertEquals(404, response.status());
        assertTrue(downstream.calls().isEmpty());
    }

    @Test
    void writeRequiresOneShotConfirmation() {
        String withoutConfirm = GatewayTestSupport.callBody(PATH_EXPORT, "req-9", null, null, Map.of());

        GatewayTestSupport.HttpResult denied =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, withoutConfirm, GatewayTestSupport.jwtFor(BOB));

        assertEquals(403, denied.status());
        assertEquals("CONFIRM_REQUIRED", auditWriter.lastFor("report.export").orElseThrow().reason());

        confirmStore.put("c-1", BOB);
        String withConfirm = GatewayTestSupport.callBody(PATH_EXPORT, "req-10", null, "c-1", Map.of());
        GatewayTestSupport.HttpResult allowed =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, withConfirm, GatewayTestSupport.jwtFor(BOB));
        assertEquals(200, allowed.status());

        GatewayTestSupport.HttpResult replayed =
                GatewayTestSupport.signedPost(baseUrl, CALL_PATH, withConfirm, GatewayTestSupport.jwtFor(BOB));
        assertEquals(403, replayed.status());
        assertFalse(auditWriter.entries().isEmpty());
    }

    @Test
    void 未授权写请求不能消耗用户的确认凭据() {
        confirmStore.put("c-denied", ALICE);
        String body = GatewayTestSupport.callBody(PATH_EXPORT, "req-denied-write", null, "c-denied", Map.of());
        GatewayTestSupport.HttpResult denied = GatewayTestSupport.signedPost(
                baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(ALICE));
        assertEquals(404, denied.status());
        assertEquals("ENDPOINT_NOT_FOUND_OR_FORBIDDEN", auditWriter.lastFor("report.export").orElseThrow().reason());
        assertTrue(downstream.calls().isEmpty());
        assertTrue(confirmStore.consume("c-denied", ALICE), "未授权请求不能消费确认凭据");
    }

    @Test
    void 其他会话不能使用确认凭据() {
        confirmStore.put("c-session", BOB);
        String body = GatewayTestSupport.callBody(PATH_EXPORT, "req-session", null, "c-session", Map.of());
        String anotherSession = body.replace("\"sessionId\":\"s-1\"", "\"sessionId\":\"s-2\"");
        assertEquals(403, GatewayTestSupport.signedPost(baseUrl, CALL_PATH, anotherSession, GatewayTestSupport.jwtFor(BOB)).status());
        assertTrue(downstream.calls().isEmpty());
        assertEquals(200, GatewayTestSupport.signedPost(baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(BOB)).status());
    }

    @Test
    void 读写类型与代码不一致时拒绝且不消耗确认() {
        serviceCatalog.mismatch = true;
        confirmStore.put("c-kind-mismatch", BOB);
        String body = GatewayTestSupport.callBody(PATH_EXPORT, "req-kind-mismatch", null, "c-kind-mismatch", Map.of());
        GatewayTestSupport.HttpResult denied = GatewayTestSupport.signedPost(
                baseUrl, CALL_PATH, body, GatewayTestSupport.jwtFor(BOB));
        assertEquals(503, denied.status());
        assertEquals("ENDPOINT_CATALOG_UNAVAILABLE", auditWriter.lastFor("report.export").orElseThrow().reason());
        assertTrue(downstream.calls().isEmpty());
        assertTrue(confirmStore.consume("c-kind-mismatch", BOB));
    }

    @Test
    void catalogIsDerivedFromTokenAndOmitsDetails() {
        var response = GatewayTestSupport.signedGet(baseUrl, CAPABILITIES_PATH, GatewayTestSupport.jwtFor(ALICE));
        assertEquals(200, response.status());
        assertTrue(response.body().contains("perf_report"));
        assertTrue(response.body().contains("doctor.performance"));
        assertFalse(response.body().contains("paramSchema"));
        assertFalse(response.body().contains("httpPath"));
        assertEquals(401, GatewayTestSupport.signedGet(baseUrl, CAPABILITIES_PATH, null).status());
    }

    @Test
    void unavailableCatalogIsNotReplacedByDatabaseMetadata() {
        serviceCatalog.unavailable = true;
        var response = GatewayTestSupport.signedGet(baseUrl, CAPABILITIES_PATH, GatewayTestSupport.jwtFor(ALICE));
        assertEquals(503, response.status());
        assertFalse(response.body().contains("paramSchema"));
    }

    @Test
    void 旧网关入口已移除且不会转发请求() {
        String body = GatewayTestSupport.callBody(PATH_PERFORMANCE, "req-old", null, null, Map.of());
        assertEquals(404, GatewayTestSupport.signedPost(baseUrl, "/v1/gateway/api-call", body,
                GatewayTestSupport.jwtFor(ALICE)).status());
        assertEquals(404, GatewayTestSupport.signedGet(baseUrl, "/v1/permission/capabilities",
                GatewayTestSupport.jwtFor(ALICE)).status());
        assertTrue(downstream.calls().isEmpty());
    }
}
