package com.djzy.assistant.agentweb.skill;

import com.djzy.assistant.agentweb.skill.SkillScriptRunner.ScriptRejected;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshot;
import java.io.IOException;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 两种后端分别记录当前归档编号。上传耗时不占数据库事务，最后通过版本号决定哪一份生效。 */
final class SnapshotRegistry {
    private static final Logger log = LoggerFactory.getLogger(SnapshotRegistry.class);
    private final NativeSnapshotStorage archives;
    private final BaseStore index;
    private final List<String> heads;
    private final List<String> pending;

    SnapshotRegistry(String store, BaseStore index, NativeSnapshotStorage archives) {
        this.archives = archives;
        this.index = index;
        heads = List.of("sandbox-workspaces", store);
        pending = List.of("sandbox-reclaim", store);
    }

    record Revision(String key, long version, SandboxSnapshot previous, SandboxSnapshot target) {
        String id() { return target.getId(); }
    }

    Revision open(String key) {
        StoreItem head = index.get(heads, key);
        String old = currentId(head, key);
        String id = "daws_" + key + "_" + UUID.randomUUID().toString().replace("-", "");
        return new Revision(key, version(head), old.isEmpty() ? null : archives.spec().build(old),
                archives.spec().build(id));
    }

    private static long version(StoreItem head) { return head == null ? 0 : head.version(); }

    private static String currentId(StoreItem head, String key) {
        if (head == null) return "";
        String id = (String) head.value().get("snapshotId");
        validate(key, id);
        return id;
    }

    // 读和删都只接受本工作区生成的编号，空值仅用于撤销从未完成的首次提交。
    private static void validate(String key, String id) {
        if (!key.matches("[0-9a-f]{32}") || id == null || (!id.isEmpty() && !id.matches("daws_" + key + "_[0-9a-f]{32}")))
            throw new IllegalStateException("快照与工作区不匹配");
    }

    void publish(Revision next, InputStream data, Runnable check) throws Exception {
        String old = next.previous() == null ? "" : next.previous().getId();
        // 先登记再传输。进程退出或提交结果不明时，后台能按版本核实，不能当场猜测该删哪一份。
        index.put(pending, next.id(), Map.of("key", next.key(), "old", old, "version", next.version(),
                "started", System.currentTimeMillis()));
        next.target().persist(data);
        if (!next.target().isRestorable()) throw new IOException("未确认工作区快照已写入");
        check.run();
        boolean updated = index.putIfVersion(heads, next.key(), Map.of("snapshotId", next.id()), next.version());
        cleanup(next.id(), updated ? old : next.id());
        if (!updated) throw new ScriptRejected("SKILL_WORKSPACE_CONFLICT", "工作区已更新，本次结果未覆盖新文件");
    }

    private void cleanup(String marker, String obsolete) {
        try {
            if (!obsolete.isEmpty()) archives.delete(obsolete);
            index.delete(pending, marker);
        } catch (RuntimeException failure) {
            log.warn("工作区归档回收待重试，原因={}", failure.getClass().getSimpleName());
        }
    }

    void reclaim() {
        long cutoff = System.currentTimeMillis() - Duration.ofHours(1).toMillis();
        for (int offset = 0; ; offset += 100) {
            List<StoreItem> page = index.search(pending, 100, offset);
            for (StoreItem item : page) {
                try {
                    if (((Number) item.value().get("started")).longValue() <= cutoff) reconcile(item);
                } catch (RuntimeException failure) {
                    log.warn("无法核对待回收快照，留待下次检查，原因={}", failure.getClass().getSimpleName());
                }
            }
            if (page.size() < 100) return;
        }
    }

    private void reconcile(StoreItem item) {
        String key = (String) item.value().get("key");
        String old = (String) item.value().get("old");
        validate(key, old);
        validate(key, item.key());
        long expected = ((Number) item.value().get("version")).longValue();
        StoreItem head = index.get(heads, key);
        String current = currentId(head, key);
        if (version(head) < expected) return;
        if (version(head) == expected) {
            // 发布者可能只是暂时失联。先让它的旧版本号失效，确保回收后它无法再发布该归档。
            if (!index.putIfVersion(heads, key, Map.of("snapshotId", current), expected)) return;
        }
        if (!old.isEmpty() && !old.equals(current)) archives.delete(old);
        cleanup(item.key(), item.key().equals(current) ? "" : item.key());
    }
}
