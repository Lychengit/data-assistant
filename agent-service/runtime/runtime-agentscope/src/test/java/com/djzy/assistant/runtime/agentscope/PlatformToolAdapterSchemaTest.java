package com.djzy.assistant.runtime.agentscope;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import com.djzy.assistant.spi.tool.EndpointToolPolicy;
import com.djzy.assistant.spi.tool.SideEffect;
import com.djzy.assistant.spi.tool.ToolCategory;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import com.djzy.assistant.spi.tool.ToolInvocationResult;
import com.djzy.assistant.spi.tool.ToolInvoker;
import com.djzy.assistant.spi.tool.ToolSpec;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionContextState;
import io.agentscope.core.tool.ToolCallParam;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

/** 验证统一接口调用的工具契约和沙箱产物读取边界。 */
class PlatformToolAdapterSchemaTest {

    private static final String UPLOAD = "doctor.export.upload";
    private static final String PATH = "/workspace/out/report.xlsx";

    private static ToolSpec callTool() {
        var tags = new HashSet<>(EndpointToolPolicy.tags(UPLOAD, true, true, true));
        tags.addAll(EndpointToolPolicy.tags("write.one", true, true, false));
        tags.addAll(EndpointToolPolicy.tags("read.one", false, false, false));
        var schema = Map.<String, Object>of(
                "type", "object",
                "properties", Map.of(
                        "endpointCode", Map.of("type", "string", "enum", List.of(UPLOAD, "write.one", "read.one")),
                        "args", Map.of("type", "object", "additionalProperties", true)),
                "required", List.of("endpointCode", "args"), "additionalProperties", false);
        return new ToolSpec(EndpointToolPolicy.TOOL_NAME, "调用", schema, SideEffect.WRITE, ToolCategory.IFACE, tags);
    }

    private static ToolInvocationRequest invoke(
            ToolSpec spec, Map<String, Object> input, SandboxArtifactReader reader) {
        var seen = new AtomicReference<ToolInvocationRequest>();
        ToolInvoker invoker = request -> {
            seen.set(request);
            return Mono.just(ToolInvocationResult.ok("ok", Map.of()));
        };
        var context = RuntimeContext.builder().userId("u").sessionId("s")
                .put(CallAttributes.TOOL_INVOKER, invoker)
                .put(CallAttributes.CONFIRM_ID, "confirm-1")
                .put(CallAttributes.SANDBOX_ARTIFACT_READER, reader)
                .build();
        var call = new ToolUseBlock("call", spec.name(), input);
        new PlatformToolAdapter(spec).callAsync(ToolCallParam.builder()
                .toolUseBlock(call).input(input).runtimeContext(context).build()).block();
        return seen.get();
    }

    @Test
    void 统一调用工具保留目录提供的契约() {
        var spec = callTool();
        assertEquals(spec.inputSchema(), new PlatformToolAdapter(spec).getParameters());
    }

    @Test
    void 普通写工具的同名字段保持原始定义和值并仍需确认() {
        var schema = Map.<String, Object>of("type", "object", "properties", Map.of(
                "sandbox_path", Map.of("type", "string", "description", "业务路径"),
                "content_base64", Map.of("type", "string")), "required", List.of("content_base64"));
        var spec = new ToolSpec("publish", "发布", schema, SideEffect.WRITE, ToolCategory.PLATFORM, Set.of());
        var adapter = new PlatformToolAdapter(spec);
        var input = Map.<String, Object>of("sandbox_path", PATH, "content_base64", "AQ==");
        assertEquals(schema, adapter.getParameters());
        assertEquals(PermissionBehavior.ASK,
                adapter.checkPermissions(input, PermissionContextState.builder().build()).block().getBehavior());
        assertEquals(input, invoke(spec, input, path -> fail("普通工具不应读取文件")).arguments());
    }

    @Test
    void 普通接口不能通过同名参数申请读取沙箱文件() {
        for (String code : List.of("read.one", "write.one")) {
            var input = Map.<String, Object>of("endpointCode", code,
                    "args", Map.of("sandbox_path", PATH, "sandboxUpload", true));
            assertEquals(input, invoke(callTool(), input, path -> fail("该接口没有沙箱上传声明")).arguments());
        }
    }

    @Test
    void 读取沙箱文件必须有明确的写入和上传声明() {
        assertFalse(EndpointToolPolicy.allowsSandboxUpload(EndpointToolPolicy.tags(UPLOAD, false, false, true), UPLOAD));
        assertFalse(EndpointToolPolicy.allowsSandboxUpload(EndpointToolPolicy.tags(UPLOAD, true, true, false), UPLOAD));
        assertTrue(EndpointToolPolicy.allowsSandboxUpload(callTool().tags(), UPLOAD));
    }

    @Test
    void 用户确认后只转换上传接口的嵌套参数() {
        var input = Map.<String, Object>of("endpointCode", UPLOAD, "args", Map.of("sandbox_path", PATH));
        var request = invoke(callTool(), input, path -> {
            assertEquals(PATH, path);
            return Optional.of("abc".getBytes(StandardCharsets.UTF_8));
        });
        assertEquals("confirm-1", request.confirmId());
        assertEquals(true, request.attributes().get(EndpointToolPolicy.WRITE_CONTEXT));
        assertEquals(UPLOAD, request.arguments().get("endpointCode"));
        assertEquals(Map.of("content_base64", "YWJj", "file_name", "report.xlsx"), request.arguments().get("args"));
        assertEquals(Map.of("sandbox_path", PATH), input.get("args"));
    }

    @Test
    void 统一工具按可信编码动态判断确认_未知编码拒绝() {
        var adapter = new PlatformToolAdapter(callTool());
        var context = PermissionContextState.builder().build();
        assertEquals(PermissionBehavior.PASSTHROUGH,
                adapter.checkPermissions(Map.of("endpointCode", "read.one", "write", true), context).block().getBehavior());
        assertEquals(PermissionBehavior.ASK,
                adapter.checkPermissions(Map.of("endpointCode", "write.one", "readOnly", true), context).block().getBehavior());
        assertEquals(PermissionBehavior.ASK,
                adapter.checkPermissions(Map.of("endpointCode", UPLOAD), context).block().getBehavior());
        assertEquals(PermissionBehavior.DENY,
                adapter.checkPermissions(Map.of("endpointCode", "unknown"), context).block().getBehavior());
    }
}
