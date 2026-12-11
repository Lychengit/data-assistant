package com.djzy.assistant.agentstate;

import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 统一远端文件系统对同一路径的相对和绝对键；冲突时拒绝猜测。 */
public final class CanonicalWorkspaceStore implements BaseStore {
    private final BaseStore delegate;

    public CanonicalWorkspaceStore(BaseStore delegate) {
        this.delegate = Objects.requireNonNull(delegate);
    }

    @Override
    public StoreItem get(List<String> namespace, String key) {
        return locate(namespace, key).item();
    }

    @Override
    public void put(List<String> namespace, String key, Map<String, Object> value) {
        delegate.put(namespace, locate(namespace, key).key(), value);
    }

    @Override
    public boolean putIfVersion(List<String> namespace, String key, Map<String, Object> value, long version) {
        return delegate.putIfVersion(namespace, locate(namespace, key).key(), value, version);
    }

    @Override
    public List<StoreItem> search(List<String> namespace, int limit, int offset) {
        return delegate.search(namespace, limit, offset);
    }

    @Override
    public void delete(List<String> namespace, String key) {
        Located found = locate(namespace, key);
        if (found.item() != null) delegate.delete(namespace, found.key());
    }

    // 把旧键和归一化后新键放在同一用户命名空间里核对，兼容历史数据并避免猜测冲突结果。
    private Located locate(List<String> namespace, String key) {
        if (key == null || key.isBlank() || key.equals("/")) throw new IllegalArgumentException("工作区文件路径无效");
        String relative = key.startsWith("/") ? key.substring(1) : key;
        if (relative.isBlank() || relative.startsWith("/")) throw new IllegalArgumentException("工作区文件路径无效");
        String absolute = "/" + relative;
        StoreItem relativeItem = delegate.get(namespace, relative);
        StoreItem absoluteItem = delegate.get(namespace, absolute);
        if (relativeItem != null && absoluteItem != null) {
            throw new IllegalStateException("工作区文件存在冲突的相对与绝对路径: " + relative);
        }
        if (absoluteItem != null) return new Located(absolute, absoluteItem);
        return new Located(relative, relativeItem);
    }

    private record Located(String key, StoreItem item) {}
}
