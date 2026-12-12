package com.djzy.assistant.iface.doctor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.common.api.CallerInfo;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.iface.doctor.InterfaceDoctorTestSupport.HttpResult;
import com.djzy.assistant.common.endpoint.RegisteredRouteCatalog;
import com.djzy.assistant.common.api.EndpointCatalogProtocol;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.security.ServiceSigner;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 医生接口的契约、代码元数据、自动身份登记与签名行为。
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.datasource.url=jdbc:h2:mem:iface-contract;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.sql.init.mode=always",
            "spring.sql.init.schema-locations=classpath:schema-h2.sql",
            "interface-doctor.allowed-callers.gateway=" + InterfaceDoctorTestSupport.GATEWAY_SECRET,
            "interface-doctor.nonce-store=memory"
        })
@Import(H2AuditConfig.class)
class DoctorApiContractTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RegisteredRouteCatalog catalog;

    @Test
    void 接口注解和入参生成可按编码查找的契约() {
        var metadata = catalog.metadata("doctor.performance").orElseThrow();
        assertEquals("/doctor/performance", metadata.httpPath());
        assertEquals(false, metadata.write());
        assertEquals(List.of("month", "metric_key"), metadata.paramSchema().get("required"));
        @SuppressWarnings("unchecked")
        Map<String, Map<String, Object>> fields =
                (Map<String, Map<String, Object>>) metadata.paramSchema().get("properties");
        assertEquals("医生 ID，必须来自可信查询结果", fields.get("doctor_id").get("description"));
        var monthPattern = java.util.regex.Pattern.compile((String) fields.get("month").get("pattern"));
        assertTrue(monthPattern.matcher("2026-12").find());
        assertFalse(monthPattern.matcher("a2026-12").find());
        assertFalse(monthPattern.matcher("2026-12\n").find());
        assertTrue(catalog.metadata("doctor.export.upload").orElseThrow().write());
        assertTrue(catalog.metadata("missing").isEmpty());
    }

    @Test
    void 每个接口必须显式声明副作用类型() throws Exception {
        assertEquals(null, AgentEndpoint.class.getDeclaredMethod("sideEffect").getDefaultValue());
        assertEquals(false, catalog.metadata("doctor.list").orElseThrow().write());
        assertEquals(true, catalog.metadata("doctor.export.upload").orElseThrow().write());
    }

    @Test
    void 新接口自动登记且重启不覆盖已有启停状态() {
        jdbc.update("DELETE FROM sys_api WHERE endpoint_code = ?", "doctor.list");
        catalog.run(null);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM sys_api WHERE endpoint_code = ?",
                Integer.class, "doctor.list"));
        Long id = jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code = ?", Long.class, "doctor.list");
        jdbc.update("UPDATE sys_api SET enabled = FALSE WHERE endpoint_code = ?", "doctor.list");
        try {
            catalog.run(null);
            assertEquals(false, jdbc.queryForObject("SELECT enabled FROM sys_api WHERE endpoint_code = ?",
                    Boolean.class, "doctor.list"));
            assertEquals(id, jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code = ?", Long.class, "doctor.list"));
        } finally {
            jdbc.update("UPDATE sys_api SET enabled = TRUE WHERE endpoint_code = ?", "doctor.list");
        }
    }

    @Test
    void 路径变化使用代码路由且保留原授权行() {
        Long id = jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code = ?", Long.class, "doctor.list");
        jdbc.update("UPDATE sys_api SET http_path = ? WHERE endpoint_code = ?", "/doctor/list-old", "doctor.list");
        try {
            catalog.run(null);
            assertEquals("/doctor/list", catalog.metadata("doctor.list").orElseThrow().httpPath());
            assertEquals(id, jdbc.queryForObject("SELECT id FROM sys_api WHERE endpoint_code = ?", Long.class, "doctor.list"));
            assertEquals("/doctor/list-old", jdbc.queryForObject("SELECT http_path FROM sys_api WHERE endpoint_code = ?",
                    String.class, "doctor.list"));
        } finally {
            jdbc.update("UPDATE sys_api SET http_path = ? WHERE endpoint_code = ?", "/doctor/list", "doctor.list");
        }
    }

    @Test
    void 参数契约由代码生成不依赖数据库中的旧配置() {
        Integer oldColumns = jdbc.queryForObject("SELECT COUNT(*) FROM INFORMATION_SCHEMA.COLUMNS "
                + "WHERE TABLE_NAME = 'SYS_API' AND COLUMN_NAME IN ('PARAM_SCHEMA', 'RESULT_SCHEMA', 'SCENARIO')", Integer.class);
        assertEquals(0, oldColumns);
        catalog.run(null);
        assertEquals(List.of("month", "metric_key"),
                catalog.metadata("doctor.performance").orElseThrow().paramSchema().get("required"));
    }

    @Test
    void 已有编码属于其他服务或副作用改变时不能自动覆盖() {
        jdbc.update("UPDATE sys_api SET service = ? WHERE endpoint_code = ?", "other-service", "doctor.list");
        try {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> catalog.run(null));
            assertEquals("other-service", jdbc.queryForObject("SELECT service FROM sys_api WHERE endpoint_code = ?",
                    String.class, "doctor.list"));
        } finally {
            jdbc.update("UPDATE sys_api SET service = ? WHERE endpoint_code = ?", "interface-doctor", "doctor.list");
        }
        jdbc.update("UPDATE sys_api SET kind = ? WHERE endpoint_code = ?", "write", "doctor.list");
        try {
            org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () -> catalog.run(null));
        } finally {
            jdbc.update("UPDATE sys_api SET kind = ? WHERE endpoint_code = ?", "read", "doctor.list");
        }
    }

    @Test
    void 接口元数据只能由签名通过的网关获取() {
        String summaries = EndpointCatalogProtocol.SUMMARIES_PATH;
        String performance = EndpointCatalogProtocol.DETAILS_PATH + "/doctor.performance";
        for (String signedPath : List.of(summaries, performance)) {
            assertEquals(401, InterfaceDoctorTestSupport.get(baseUrl(), signedPath, Map.of()).status());
            var signed = ServiceSigner.sign(InterfaceDoctorTestSupport.GATEWAY, "GET", signedPath, Map.of(), "");
            var response = InterfaceDoctorTestSupport.get(baseUrl(), signedPath, signed);
            assertEquals(200, response.status(), response.body());
            assertTrue(response.body().contains("doctor.performance"));
            assertEquals(signedPath.equals(performance), response.body().contains("paramSchema"));
            assertTrue(response.body().contains(signedPath.equals(performance) ? "metric_key" : "doctor.export.upload"));
        }
    }

    @Test
    void 签名信封中的code与当前路由不一致时拒绝查询() {
        String path = InterfaceDoctorTestSupport.PATH_PERFORMANCE;
        CallerInfo caller = new CallerInfo("alice", "req-mismatch", "trace", null, null, "doctor.list");
        String body = InterfaceDoctorTestSupport.wireEnvelope(caller,
                Map.of("month", "2026-08", "metric_key", "outpatient_visits"));
        HttpResult result = InterfaceDoctorTestSupport.signedPost(baseUrl(), path, body);
        assertEquals(409, result.status());
        assertTrue(!result.body().contains("张医生"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_access_audit WHERE request_id = ? AND reason = ?",
                Integer.class, "req-mismatch", "ENDPOINT_IDENTITY_MISMATCH"));
    }

    @Test
    void 签名信封绑定当前实例的元数据版本() {
        String path = InterfaceDoctorTestSupport.PATH_PERFORMANCE;
        String version = catalog.metadata("doctor.performance").orElseThrow().metadataVersion();
        assertTrue(version.matches("[a-f0-9]{64}"));
        Map<String, Object> args = Map.of("month", "2026-08", "metric_key", "outpatient_visits");
        var caller = new CallerInfo("alice", "req-version-ok", "trace", null, null, "doctor.performance", version);
        HttpResult accepted = InterfaceDoctorTestSupport.signedPost(baseUrl(), path,
                InterfaceDoctorTestSupport.wireEnvelope(caller, args));
        assertEquals(200, accepted.status(), accepted.body());
        var stale = new CallerInfo("alice", "req-version-stale", "trace", null, null, "doctor.performance", "0".repeat(64));
        HttpResult rejected = InterfaceDoctorTestSupport.signedPost(baseUrl(), path,
                InterfaceDoctorTestSupport.wireEnvelope(stale, args));
        assertEquals(409, rejected.status());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM data_access_audit WHERE request_id = ? AND reason = ?",
                Integer.class, "req-version-stale", "ENDPOINT_IDENTITY_MISMATCH"));
    }

    private String baseUrl() {
        return "http://localhost:" + port;
    }

    @Test
    void performanceReturnsOnlyDeclaredColumnsWithProvenance() {
        String body = InterfaceDoctorTestSupport.envelope(
                "alice",
                InterfaceDoctorTestSupport.PATH_PERFORMANCE,
                Map.of("month", "2026-08", "metric_key", "outpatient_visits", "dept_code", "心内科"));

        HttpResult result =
                InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

        assertEquals(200, result.status(), result.body());
        Map<String, Object> response = read(result.body());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) response.get("rows");
        assertEquals(2, rows.size());
        // 返回字段就是 SQL 里显式列出的那几个（没有 SELECT *，也就没有"多返回一列"这种可能）
        assertEquals(List.of("doctor_id", "doctor_name", "dept_code", "stat_month", "metric_key", "metric_value"),
                List.copyOf(rows.get(0).keySet()));
        // 溯源标注（§6.5）：单位与口径必须跟着数据一起回去，而不是让模型去猜
        @SuppressWarnings("unchecked")
        Map<String, Object> provenance = (Map<String, Object>) response.get("provenance");
        assertEquals("interface-doctor", provenance.get("service"));
        assertEquals(InterfaceDoctorTestSupport.PATH_PERFORMANCE, provenance.get("httpPath"));
        assertEquals("outpatient_visits", provenance.get("metricKey"));
        assertEquals("人次", provenance.get("unit"));
    }

    @Test
    void metricKeyMustHitTheDictionary() {
        String body = InterfaceDoctorTestSupport.envelope(
                "alice",
                InterfaceDoctorTestSupport.PATH_PERFORMANCE,
                Map.of("month", "2026-08", "metric_key", "自己编的指标"));

        HttpResult result =
                InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

        assertEquals(400, result.status(), result.body());
        assertTrue(result.body().contains(UnifiedErrors.INVALID_REQUEST));
        // 失败也要留痕（切面的 error 分支），否则"谁试了不存在的指标"查不到
        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT outcome, http_path FROM data_access_audit ORDER BY id DESC LIMIT 1");
        assertEquals("ERROR", audit.get("outcome"));
        assertEquals(InterfaceDoctorTestSupport.PATH_PERFORMANCE, audit.get("http_path"));
    }

    /**
     * 月份必须是真实存在的月份，不是「四位数字-两位数字」。
     *
     * <p>实测缺口：`2026-13` 以前能一路走到 SQL，比不到任何行，于是回 200 + 空结果——
     * 对模型来说这和「这个月确实没数据」完全一样，它会照实汇报，而正确的行为是当场拒绝。
     * 空结果必须只表示「查询成立但范围内没有数据」，不能兼职表示「参数本身是错的」。
     */
    @Test
    void impossibleMonthIsRejectedInsteadOfReturningEmpty() {
        for (String month : List.of("2026-13", "2026-00", "2026-99")) {
            String body = InterfaceDoctorTestSupport.envelope(
                    "alice",
                    InterfaceDoctorTestSupport.PATH_PERFORMANCE,
                    Map.of("month", month, "metric_key", "outpatient_visits"));

            HttpResult result =
                    InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

            assertEquals(400, result.status(), month + " 应该被拒：" + result.body());
            assertTrue(result.body().contains(UnifiedErrors.INVALID_REQUEST), result.body());
        }
    }

    @Test
    void missingRequiredArgumentIsRejected() {
        String body = InterfaceDoctorTestSupport.envelope(
                "alice", InterfaceDoctorTestSupport.PATH_PERFORMANCE, Map.of("metric_key", "outpatient_visits"));

        HttpResult result =
                InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

        assertEquals(400, result.status(), result.body());
        assertTrue(result.body().contains(UnifiedErrors.INVALID_REQUEST));
    }

    /**
     * 参数白名单来自代码：DTO 里没有的字段一律 400。
     *
     * <p>未知字段由 {@code fail-on-unknown-properties} 拒绝；模型侧参数契约由同一 DTO 生成。
     */
    @Test
    void undeclaredArgumentIsRejected() {
        String body = InterfaceDoctorTestSupport.envelope(
                "alice",
                InterfaceDoctorTestSupport.PATH_PERFORMANCE,
                Map.of("month", "2026-08", "metric_key", "outpatient_visits", "dept", "心内科"));

        HttpResult result =
                InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

        assertEquals(403, result.status(), result.body());
        assertTrue(result.body().contains(UnifiedErrors.FORBIDDEN));
    }

    /**
     * 网关那一侧**真实序列化**出来的信封，接口服务必须收得下。
     *
     * <p>这条守的是两侧之间的缝：{@code ApiEnvelope} / {@code CallerInfo} 是"网关写、接口服务读"的线上格式，
     * 而接口服务开了 {@code fail-on-unknown-properties}——身份块也不放宽（多认一个字段就等于多一条影响可信身份的路）。
     * 于是 record 上任何 {@code getXxx()} / {@code isXxx()} 形状的派生方法都会被 Jackson 当成属性写进信封，
     * 让每次调用在网关"放行"（审计 ALLOW）之后被接口服务整单拒收：两头看日志都对，只有模型拿到拒绝。
     * 这类漂移在两侧各自的单测里都是绿的，只有把网关的序列化结果喂给本服务才照得出来。
     */
    @Test
    void gatewaySerializedEnvelopeIsAccepted() {
        CallerInfo caller = new CallerInfo("alice", "req-wire-1", "trace-wire-1", "skill-doctor-performance", null);
        String body = InterfaceDoctorTestSupport.wireEnvelope(
                caller, Map.of("month", "2026-08", "metric_key", "outpatient_visits"));

        HttpResult result =
                InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_PERFORMANCE, body);

        assertEquals(200, result.status(), result.body());
        Map<String, Object> response = read(result.body());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) response.get("rows");
        assertTrue(rows != null && !rows.isEmpty(), result.body());
    }

    @Test
    void listReturnsDoctorRosterFilteredByDept() {
        String body = InterfaceDoctorTestSupport.envelope(
                "alice", InterfaceDoctorTestSupport.PATH_LIST, Map.of("dept_code", "呼吸科"));

        HttpResult result = InterfaceDoctorTestSupport.signedPost(baseUrl(), InterfaceDoctorTestSupport.PATH_LIST, body);

        assertEquals(200, result.status(), result.body());
        Map<String, Object> response = read(result.body());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> rows = (List<Map<String, Object>>) response.get("rows");
        assertEquals(2, rows.size());
        assertEquals(List.of("doctor_id", "doctor_name", "dept_code"), List.copyOf(rows.get(0).keySet()));

        Map<String, Object> audit = jdbc.queryForMap(
                "SELECT outcome, user_id, service, http_path, row_count FROM data_access_audit"
                        + " ORDER BY id DESC LIMIT 1");
        assertEquals("ALLOW", audit.get("outcome"));
        assertEquals("alice", audit.get("user_id"));
        assertEquals("interface-doctor", audit.get("service"));
        assertEquals(InterfaceDoctorTestSupport.PATH_LIST, audit.get("http_path"));
        assertEquals(2, audit.get("row_count"));
    }

    private static Map<String, Object> read(String json) {
        try {
            return MAPPER.readValue(json, new TypeReference<Map<String, Object>>() {});
        } catch (Exception e) {
            throw new IllegalStateException("响应不是 JSON：" + json, e);
        }
    }
}
