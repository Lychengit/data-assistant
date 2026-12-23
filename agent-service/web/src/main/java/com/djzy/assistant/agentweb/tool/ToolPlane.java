package com.djzy.assistant.agentweb.tool;

import com.djzy.assistant.spi.tool.ToolCatalog;
import com.djzy.assistant.spi.tool.ToolInvoker;

/**
 * 工具面（§4.8 节点 A + §19.7 节点 E）：**看得见什么**与**怎么调**都只由网关给。
 *
 * <p>两个方法都要求每轮重新取：权限变更 ≤15 分钟延迟生效（§19.4），而骨架期本就零缓存直查 PG（§0.3-4），
 * 所以我们不给自己留「缓存里还看得见、实际已被撤权」的窗口。
 */
public interface ToolPlane {

    /** 节点 A：按用户凭证取可见工具清单（拿不到范围明细，§4.3）。 */
    ToolCatalog catalogFor(String bearerToken);

    /** 节点 E 的调用端：每次调用都带用户凭证走网关，网关单点判定（§19.7）。 */
    ToolInvoker invokerFor(String bearerToken);

    /** 下载正式分析附件前，按当前用户重新校验来源授权与接口版本。 */
    default void verifyAnalysisSources(String token, java.util.Map<String, String> versions) {
        throw new SecurityException();
    }

    /** 未接数据面的骨架形态：清单为空，运行时调不到任何工具（不是「放行」而是「无工具」）。 */
    static ToolPlane empty() {
        return new ToolPlane() {
            @Override
            public ToolCatalog catalogFor(String bearerToken) {
                return ToolCatalog.empty();
            }

            @Override
            public ToolInvoker invokerFor(String bearerToken) {
                return request -> reactor.core.publisher.Mono.fromSupplier(() ->
                        com.djzy.assistant.spi.tool.ToolInvocationResult.denied(
                                com.djzy.assistant.common.error.UnifiedErrors.FORBIDDEN, "TOOL_PLANE_NOT_CONFIGURED"));
            }
        };
    }
}
