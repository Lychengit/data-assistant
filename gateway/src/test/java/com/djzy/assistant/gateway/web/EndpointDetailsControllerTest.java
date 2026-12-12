package com.djzy.assistant.gateway.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.djzy.assistant.common.api.ApiDescriptor;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ApiRegistry;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.permission.PermissionRepository;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.GatewayTestSupport;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import com.djzy.assistant.gateway.core.InterfaceMetadata;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class EndpointDetailsControllerTest {
    private final ApiDescriptor api = new ApiDescriptor(7, "医生", "interface-doctor", "POST", "/doctor/list",
            ApiKind.READ, true, "doctor.list");
    private final InterfaceMetadata metadata = new InterfaceMetadata("doctor.list", "医生名单", "查医生",
            List.of("查名单"), List.of(), "interface-doctor", "POST", "/doctor/list", false,
            Map.of("type", "object"), Map.of("type", "object", "properties", Map.of("name", Map.of("type", "string"))), "a".repeat(64));
    private boolean allowed = true;
    private boolean roleSkillGranted;
    private final PermissionRepository permissions = new PermissionRepository() {
        public List<String> roleIdsOf(String userId) { return List.of("role"); }
        public List<String> skillCodesOfRoles(List<String> roles) { return roleSkillGranted ? List.of("report") : List.of(); }
        public List<Long> approvedApiIdsOfSkill(String skill) { return skill.equals("report") ? List.of(7L) : List.of(); }
        public List<Long> directApiIdsOfRoles(List<String> roles) { return allowed ? List.of(7L) : List.of(); }
    };
    private final ApiRegistry registry = new ApiRegistry() {
        public Optional<ApiDescriptor> findByCode(String code) { return "doctor.list".equals(code) ? Optional.of(api) : Optional.empty(); }
        public List<ApiDescriptor> findByIds(Collection<Long> ids) { return ids.contains(7L) ? List.of(api) : List.of(); }
    };

    @Test
    void 按当前授权返回模型详情_不泄露内部路由_撤权立即失效() {
        var controller = controller(ignored -> Map.of("doctor.list", metadata));
        var request = new EndpointDetailsController.Request("doctor.list");
        var result = controller.resolve(UserContext.of("alice"), request);
        assertEquals(200, result.getStatusCode().value());
        @SuppressWarnings("unchecked") Map<String, Object> body = (Map<String, Object>) result.getBody();
        assertEquals("doctor.list", body.get("endpointCode"));
        assertTrue(body.containsKey("paramSchema"));
        assertTrue(body.containsKey("resultSchema"));
        assertFalse(body.containsKey("service"));
        assertFalse(body.containsKey("httpPath"));
        assertFalse(body.containsKey("httpMethod"));
        @SuppressWarnings("unchecked") Map<String, Object> catalog =
                (Map<String, Object>) controller.catalog(UserContext.of("alice")).getBody();
        @SuppressWarnings("unchecked") List<Map<String, Object>> summaries =
                (List<Map<String, Object>>) catalog.get("endpoints");
        assertEquals("doctor.list", summaries.get(0).get("endpointCode"));
        assertFalse(summaries.get(0).containsKey("paramSchema"));
        assertFalse(summaries.get(0).containsKey("resultSchema"));
        assertFalse(summaries.get(0).containsKey("httpPath"));
        allowed = false;
        assertEquals(404, controller.resolve(UserContext.of("alice"), request).getStatusCode().value());
        @SuppressWarnings("unchecked") Map<String, Object> revoked =
                (Map<String, Object>) controller.catalog(UserContext.of("alice")).getBody();
        assertEquals(List.of(), revoked.get("endpoints"));
    }

    @Test
    void 角色技能接口可发现且目录只显示当前可见技能的绑定() {
        allowed = false;
        roleSkillGranted = true;
        var controller = controller(ignored -> Map.of("doctor.list", metadata));
        @SuppressWarnings("unchecked") Map<String, Object> body =
                (Map<String, Object>) controller.catalog(UserContext.of("alice")).getBody();
        assertEquals(Map.of("report", List.of("doctor.list")), body.get("skillEndpoints"));
        @SuppressWarnings("unchecked") List<Map<String, Object>> endpoints = (List<Map<String, Object>>) body.get("endpoints");
        assertEquals("doctor.list", endpoints.getFirst().get("endpointCode"));
        assertFalse(endpoints.getFirst().containsKey("directCallable"));
        assertEquals(200, controller.resolve(UserContext.of("alice"),
                new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
        roleSkillGranted = false;
        assertEquals(404, controller.resolve(UserContext.of("alice"),
                new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
    }

    @Test
    void 详情只读取目标接口服务且未授权时不读取元数据() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var controller = controller(requested -> {
            calls.incrementAndGet();
            assertEquals("doctor.list", requested.endpointCode());
            return Map.of("doctor.list", metadata);
        });
        assertEquals(200, controller.resolve(UserContext.of("alice"),
                new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
        allowed = false;
        assertEquals(404, controller.resolve(UserContext.of("alice"),
                new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
        assertEquals(1, calls.get());
    }

    @Test
    void 路径变更不改变业务身份_读写冲突和元数据故障被拒绝() {
        java.util.function.Function<ApiDescriptor, Map<String, InterfaceMetadata>> mismatch = ignored -> Map.of("doctor.list", new InterfaceMetadata("doctor.list", "医生", "",
                List.of(), List.of(), "interface-doctor", "POST", "/doctor/other", false, Map.of(), "a".repeat(64)));
        var controller = controller(mismatch);
        assertEquals(200, controller.resolve(UserContext.of("alice"), new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
        java.util.function.Function<ApiDescriptor, Map<String, InterfaceMetadata>> wrongKind = ignored -> Map.of("doctor.list", new InterfaceMetadata("doctor.list", "医生", "",
                List.of(), List.of(), "interface-doctor", "POST", "/doctor/list", true, Map.of(), "a".repeat(64)));
        controller = controller(wrongKind);
        assertEquals(503, controller.resolve(UserContext.of("alice"), new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
        controller = controller(ignored -> { throw new IllegalStateException("offline"); });
        assertEquals(503, controller.resolve(UserContext.of("alice"), new EndpointDetailsController.Request("doctor.list")).getStatusCode().value());
    }

    private EndpointDetailsController controller(java.util.function.Function<ApiDescriptor, Map<String, InterfaceMetadata>> source) {
        AuthorizationService auth = new AuthorizationService(permissions);
        return new EndpointDetailsController(new AuthorizedInterfaceCatalog(auth, registry, GatewayTestSupport.catalogFrom(source)));
    }
}
