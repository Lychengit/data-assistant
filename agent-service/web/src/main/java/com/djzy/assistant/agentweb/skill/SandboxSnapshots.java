package com.djzy.assistant.agentweb.skill;

import com.djzy.assistant.agentstate.PlatformLiveTurnStore;
import com.djzy.assistant.agentstate.PlatformWorkspaceStore;
import com.djzy.assistant.agentstate.SessionOwnership;
import com.djzy.assistant.agentweb.session.TurnStopSignalStore;
import com.djzy.assistant.agentweb.skill.SkillScriptRunner.ScriptRejected;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.djzy.assistant.runtime.agentscope.SandboxWorkspace;
import com.djzy.assistant.runtime.agentscope.WorkspaceDockerClient.WorkspaceTooLargeException;
import com.djzy.assistant.spi.AgentTurn;
import com.djzy.assistant.spi.tool.ToolInvocationRequest;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshot;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.scheduling.annotation.Scheduled;

/** 工作区由运行时身份决定。一个脚本调用和一次整轮沙箱执行各自绑定一个快照读写周期。 */
public final class SandboxSnapshots implements SandboxWorkspace {
    private final long maxBytes;
    private final SessionOwnership sessions;
    private final PlatformLiveTurnStore live;
    private final TurnStopSignalStore stops;
    private final SqlMapper sql;
    private final SnapshotRegistry registry;

    public SandboxSnapshots(String store, long maxBytes, DataSource source, ObjectStorage objects,
                            PlatformLiveTurnStore live, TurnStopSignalStore stops) {
        this.maxBytes = maxBytes;
        this.live = live;
        this.stops = stops;
        sessions = new SessionOwnership(source);
        sql = new SqlMapper(source, SandboxSnapshots.class);
        registry = new SnapshotRegistry(store, PlatformWorkspaceStore.create(source),
                new NativeSnapshotStorage(store, source, objects));
    }

    @Override public long maxBytes() { return maxBytes; }

    public Save openScript(ToolInvocationRequest request) {
        return bind("skill", request.userId(), request.sessionId(), request.turnId(),
                (String) request.attributes().get(AgentTurn.ATTR_SCHEDULED_RUN));
    }

    @Override
    public Save open(String login, String sessionId, String turnId, String scheduledRunId) {
        return bind("round", login, sessionId, turnId, scheduledRunId);
    }

    private Save bind(String kind, String login, String session, String turn, String run) {
        if (login == null || session == null || turn == null || turn.isBlank()) throw expired();
        long owner = activeOwner(login, session, turn, run);
        Runnable check = () -> {
            if (activeOwner(login, session, turn, run) != owner) throw expired();
        };
        return new Binding(registry.open(key(kind, owner, session, run)), check);
    }

    private long activeOwner(String login, String session, String turn, String run) {
        Long owner = sessions.ownerId(login, session);
        if (owner == null || stops.isRequested(session, turn)
                || live.load(login, session).filter(state -> turn.equals(state.getTurnId())).isEmpty()) throw expired();
        // 定时任务即使发回同一条聊天，也只能在同一期内续用文件。
        if (run != null && !Boolean.TRUE.equals(sql.one("running", Map.of(
                "owner", owner, "login", login, "session", session, "turn", turn, "run", run)))) throw expired();
        return owner;
    }

    private static ScriptRejected expired() {
        return new ScriptRejected("SKILL_WORKSPACE_EXPIRED", "会话归属或当前执行已失效，不能读写工作区");
    }

    private static String key(String kind, long owner, String session, String run) {
        String identity = kind + ":" + owner + ":" + (run == null ? "chat" : run) + ":" + session;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Scheduled(initialDelay = 600_000, fixedDelay = 600_000)
    public void reclaim() {
        registry.reclaim();
    }

    /** SDK 传入的是容器编号。每次容器都不同，实际恢复只认打开时绑定的工作区版本。 */
    private final class Binding implements Save, SandboxSnapshot {
        private final SnapshotRegistry.Revision revision;
        private final Runnable check;
        private volatile boolean saved;
        private boolean restored;

        private Binding(SnapshotRegistry.Revision revision, Runnable check) {
            this.revision = revision;
            this.check = check;
        }

        @Override public SandboxSnapshot build(String containerId) { return this; }
        @Override public String getId() { return revision.id(); }
        @Override public String getType() { return revision.target().getType(); }
        @Override public long maxBytes() { return maxBytes; }
        @Override public boolean isPersistenceEnabled() { return true; }

        @Override
        public boolean isRestorable() throws Exception {
            if (revision.previous() == null) return false;
            if (!revision.previous().isRestorable()) throw new IOException("已登记的工作区快照丢失");
            return true;
        }

        @Override
        public InputStream restore() throws Exception {
            check.run();
            InputStream archive = revision.previous().restore();
            if (archive == null) throw new IOException("未能读取已登记的工作区快照");
            restored = true;
            return archive;
        }

        @Override
        public void persist(InputStream archive) throws Exception {
            if (revision.previous() != null && !restored) throw new IOException("未恢复之前的文件，已拒绝保存");
            check.run();
            // 当前 SDK 返回完整的内存 tar，打包前已在容器内检查，这里再按实际字节复核。
            if (!(archive instanceof ByteArrayInputStream bytes)) throw new IOException("无法核对工作区归档长度");
            if (bytes.available() > maxBytes) throw new WorkspaceTooLargeException(maxBytes);
            if (bytes.available() < 1024) throw new IOException("工作区归档不完整");
            // 初次执行只输出文本时省去空包。已有文件被全部清空时仍要发布新版本。
            if (revision.previous() != null || !empty(bytes)) registry.publish(revision, bytes, check);
            saved = true;
        }

        @Override public void verifySaved() {
            if (!saved) throw new IllegalStateException("沙箱未确认本轮工作区已保存");
        }
    }

    // GNU tar 首块是根目录 ./ 的文件头。第二块为全零块，表示没有其他条目。
    private static boolean empty(ByteArrayInputStream bytes) {
        bytes.mark(1024);
        try {
            if (bytes.read() != '.' || bytes.read() != '/' || bytes.read() != 0 || bytes.skip(509) != 509) return false;
            for (int i = 0; i < 512; i++) if (bytes.read() != 0) return false;
            return true;
        } finally {
            bytes.reset();
        }
    }
}
