package com.djzy.assistant.common.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiKind;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class JdbcApiRegistryTest {

    private JdbcApiRegistry registry;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        DataSource dataSource = PersistenceTestSupport.dataSource();
        jdbc = PersistenceTestSupport.template(dataSource);
        jdbc.update("INSERT INTO sys_api (id, name, service, http_method, http_path, kind, resource, param_schema, scenario, result_schema, enabled) VALUES "
                + "(1,'医生绩效','interface-doctor','POST','/doctor/performance','read','doctor','{\"month\":\"string\"}','查某月门诊量时用它','{\"metric_value\":{\"type\":\"number\",\"description\":\"指标值\"}}',TRUE),"
                + "(2,'导出报表','interface-doctor','post','/report/export','write','report',NULL,NULL,NULL,FALSE)");
        jdbc.update("UPDATE sys_api SET endpoint_code = ? WHERE id = ?", "doctor.performance", 1);
        registry = new JdbcApiRegistry(jdbc);
    }

    @Test
    void resolvesByEndpointCode() {
        ApiDescriptor descriptor = registry.findByCode("doctor.performance").orElseThrow();

        assertEquals(1L, descriptor.id());
        assertEquals("interface-doctor", descriptor.service());
        assertEquals("POST", descriptor.httpMethod());
        assertEquals("/doctor/performance", descriptor.httpPath());
        assertEquals(ApiKind.READ, descriptor.kind());
        assertEquals("string", descriptor.paramSchema().get("month"));
        assertTrue(descriptor.enabled());
        assertEquals("查某月门诊量时用它", descriptor.scenario());
        assertEquals("指标值", ((java.util.Map<?, ?>) descriptor.resultSchema().get("metric_value")).get("description"));
    }

    @Test
    void findByIdsKeepsOnlyKnownRows() {
        assertEquals(1, registry.findByIds(java.util.List.of(1L, 999L)).size());
        assertTrue(registry.findByIds(java.util.List.of()).isEmpty());
        assertTrue(registry.findByIds(null).isEmpty());
    }

    @Test
    void 业务编码查询保持授权行身份_路径改变不改变编码() {
        ApiDescriptor before = registry.findByCode("doctor.performance").orElseThrow();
        assertEquals(1L, before.id());
        assertEquals("doctor.performance", before.endpointCode());
        jdbc.update("UPDATE sys_api SET http_path = ? WHERE id = ?", "/doctor/new-performance", 1);
        ApiDescriptor after = registry.findByCode("doctor.performance").orElseThrow();
        assertEquals(before.id(), after.id());
        assertEquals("/doctor/new-performance", after.httpPath());
        assertTrue(registry.findByCode("missing").isEmpty());
        assertTrue(registry.findByCode("bad code").isEmpty());
    }

    @Test
    void 未知副作用类型不能默认为只读() {
        jdbc.update("UPDATE sys_api SET kind = ? WHERE id = ?", "unknown", 1);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class,
                () -> registry.findByCode("doctor.performance"));
    }
}
