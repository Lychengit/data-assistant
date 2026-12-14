package com.djzy.assistant.agentweb.skill;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.storage.ObjectStorage;
import io.agentscope.extensions.jdbc.dialect.AbstractJdbcDialect;
import io.agentscope.extensions.jdbc.snapshot.JdbcSnapshotSpec;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotClient;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import java.io.ByteArrayInputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import javax.sql.DataSource;

/** 归档读写使用 AgentScope 原生快照，回收只接受平台分配的工作区快照编号。 */
public final class NativeSnapshotStorage {
    private static final Pattern ID = Pattern.compile("daws_[0-9a-f]{32}_[0-9a-f]{32}");
    private final SandboxSnapshotSpec spec;
    private final Consumer<String> deleteArchive;

    public NativeSnapshotStorage(String store, DataSource dataSource, ObjectStorage objectStorage) {
        if ("jdbc".equals(store)) {
            // SDK 对同一编号执行 upsert。每次写入的编号由调用方单独分配，避免覆盖在用归档。
            var dialect = AbstractJdbcDialect.from(dataSource).autoCreateTable(false).build();
            spec = new JdbcSnapshotSpec(dataSource, dialect);
            var mapper = new SqlMapper(dataSource, NativeSnapshotStorage.class);
            deleteArchive = id -> mapper.write("deleteSnapshot", Map.of("snapshotId", id));
        } else if ("minio".equals(store)) {
            if (objectStorage == null) throw new IllegalArgumentException("MinIO 快照需要配置对象存储");
            spec = new RemoteSnapshotSpec(new MinioClient(objectStorage));
            deleteArchive = id -> objectStorage.delete(objectKey(id));
        } else {
            throw new IllegalArgumentException("沙箱快照存储仅支持 jdbc 或 minio");
        }
    }

    public SandboxSnapshotSpec spec() {
        return spec;
    }

    /** 原生接口没有删除方法。只回收调用方已确认失效的单份归档，允许重复清理。 */
    public void delete(String snapshotId) {
        checkId(snapshotId);
        deleteArchive.accept(snapshotId);
    }

    private static void checkId(String id) {
        if (id == null || !ID.matcher(id).matches()) throw new IllegalArgumentException("工作区快照编号无效");
    }

    private static String objectKey(String id) {
        checkId(id);
        return "sandbox-snapshots/" + id + ".tar";
    }

    private record MinioClient(ObjectStorage storage) implements RemoteSnapshotClient {
        @Override
        public void upload(String id, InputStream data) throws IOException {
            String key = objectKey(id);
            // beta2 的 Docker 归档已全部在内存中，直接复用其剩余长度，避免再复制一份。
            if (data instanceof ByteArrayInputStream bytes) {
                put(key, bytes, bytes.available());
                return;
            }
            // 普通流的 available() 不能表示总长度。先写临时文件计长，再交给 S3 条件写入。
            var temp = Files.createTempFile("data-assistant-snapshot-", ".tar");
            try {
                long length;
                try (var out = Files.newOutputStream(temp)) {
                    length = data.transferTo(out);
                }
                try (var in = Files.newInputStream(temp)) {
                    put(key, in, length);
                }
            } finally {
                Files.deleteIfExists(temp);
            }
        }

        private void put(String key, InputStream data, long length) throws IOException {
            if (length == 0) throw new IOException("未取得工作区归档");
            if (!storage.putStreamIfAbsent(key, data, length)) throw new IOException("工作区快照编号已存在");
        }

        @Override
        public InputStream download(String id) throws IOException {
            // 已登记的归档丢失时必须上报，避免用空工作区替代历史文件。
            return storage.openStream(objectKey(id)).orElseThrow(() -> new FileNotFoundException("工作区快照不存在"));
        }

        @Override
        public boolean exists(String id) {
            return storage.exists(objectKey(id));
        }
    }
}
