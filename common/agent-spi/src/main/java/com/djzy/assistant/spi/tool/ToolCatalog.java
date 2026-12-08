package com.djzy.assistant.spi.tool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 本轮可执行工具清单及用于说明的接口可用状态。
 */
public final class ToolCatalog {

    private static final ToolCatalog EMPTY = new ToolCatalog(List.of(), Map.of());

    private final List<ToolSpec> tools;
    private final Map<String, ToolSpec> byName;
    private final Map<String, String> unavailableEndpoints;

    private ToolCatalog(List<ToolSpec> tools, Map<String, String> unavailableEndpoints) {
        this.tools = List.copyOf(tools);
        this.unavailableEndpoints = Map.copyOf(unavailableEndpoints);
        Map<String, ToolSpec> m = new LinkedHashMap<>();
        for (ToolSpec t : this.tools) {
            m.put(t.name(), t);
        }
        this.byName = Map.copyOf(m);
    }

    public static ToolCatalog empty() {
        return EMPTY;
    }

    public static ToolCatalog of(List<ToolSpec> tools) {
        return of(tools, Map.of());
    }

    public static ToolCatalog of(List<ToolSpec> tools, Map<String, String> unavailableEndpoints) {
        List<ToolSpec> visible = tools == null ? List.of() : tools;
        return visible.isEmpty() && unavailableEndpoints.isEmpty() ? EMPTY : new ToolCatalog(visible, unavailableEndpoints);
    }

    /** 已授权但目录暂不可读的接口显示名，仅用于说明，不能注册为工具。 */
    public Map<String, String> unavailableEndpoints() {
        return unavailableEndpoints;
    }

    public List<ToolSpec> all() {
        return tools;
    }

    public Optional<ToolSpec> find(String name) {
        return Optional.ofNullable(byName.get(name));
    }

    public boolean contains(String name) {
        return byName.containsKey(name);
    }

    public int size() {
        return tools.size();
    }
}
