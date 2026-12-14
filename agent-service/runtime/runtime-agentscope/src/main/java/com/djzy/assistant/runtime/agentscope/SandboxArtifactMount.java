package com.djzy.assistant.runtime.agentscope;

import io.agentscope.harness.agent.sandbox.layout.BindMountEntry;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Optional;

/**
 * 整轮沙箱把 out 挂到授权的工件目录。启用快照时按用户、聊天和定时期次隔离。
 * SDK 会排除挂载目录，out 只用于同节点的文件上传，跨节点恢复的文件应放在工作区内。
 */
final class SandboxArtifactMount {

    static final String CONTAINER_DIR = "out";

    private final Path root;

    SandboxArtifactMount(Path root) {
        this.root = root;
    }

    /** 聊天确认续跑沿用原目录，不同定时执行期次各用一个目录。三项均来自可信调用上下文。 */
    static String sessionKey(String userId, String sessionId, String scheduledRunId) {
        if (userId == null || userId.isBlank() || sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("沙箱工件目录缺少用户或会话");
        }
        return SandboxUserDirectory.digest(userId + "\0" + sessionId + "\0"
                + (scheduledRunId == null ? "" : scheduledRunId));
    }

    /** 这个用户的工件目录（**会创建**；宿主侧挂载点必须真实存在，否则 docker 会当成要新建的匿名卷）。 */
    Path prepareUserDir(String userId) throws IOException {
        Path dir = userDir(userId);
        Files.createDirectories(dir);
        if (!dir.toRealPath().equals(root.toRealPath().resolve(dir.getFileName()))) {
            throw new IOException("用户工件目录不允许重定向");
        }
        return dir;
    }

    /** 这个用户的工件目录（只算路径，不碰磁盘：读的那条路不该有副作用）。 */
    Path userDir(String userId) {
        return root.resolve(SandboxUserDirectory.dirNameFor(userId));
    }

    /**
     * 造那条挂载声明。
     *
     * <p>{@code readOnly=false}：脚本要往里写。{@code ephemeral=true}：它是「每轮重新挂上」的东西，
     * 不是要写进容器工作区的内容（框架的 {@code WorkspaceSpecApplier} 按这个标志决定分支 A 里要不要重新应用）。
     */
    BindMountEntry entry(Path userDir) {
        BindMountEntry entry = new BindMountEntry();
        entry.setHostPath(userDir.toAbsolutePath().normalize().toString());
        entry.setReadOnly(false);
        entry.setEphemeral(true);
        return entry;
    }

    /** 只读本次挂载目录中的普通文件。链接、无效路径、文件缺失均不再转给通用工作区。 */
    Optional<byte[]> read(String userId, String workspaceRoot, String sandboxPath) {
        Optional<Path> target = hostPathFor(userId, workspaceRoot, sandboxPath);
        if (target.isEmpty()) return Optional.empty();
        try {
            Path file = target.get();
            Path relative = root.toAbsolutePath().normalize().relativize(file);
            // 同时检查中间目录，防止路径文字在 out 下而真实文件在其他位置。
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                    || !file.toRealPath().equals(root.toRealPath().resolve(relative))) {
                return Optional.empty();
            }
            try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                return Optional.of(stream.readAllBytes());
            }
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    /** 支持 /workspace/out/report.xlsx 和 out/report.xlsx 两种写法。 */
    Optional<Path> hostPathFor(String userId, String workspaceRoot, String sandboxPath) {
        if (sandboxPath == null || sandboxPath.isBlank()) {
            return Optional.empty();
        }
        String path = sandboxPath.trim().replace('\\', '/');
        String rootPrefix = (workspaceRoot == null || workspaceRoot.isBlank()) ? null : trimSlashes(workspaceRoot);
        if (rootPrefix != null && path.startsWith("/" + rootPrefix + "/")) {
            path = path.substring(rootPrefix.length() + 2);
        }
        if (!path.startsWith(CONTAINER_DIR + "/")) {
            return Optional.empty();
        }
        String relative = path.substring(CONTAINER_DIR.length() + 1);
        if (relative.isBlank()) {
            return Optional.empty();
        }
        try {
            Path userDir = userDir(userId).toAbsolutePath().normalize();
            Path target = userDir.resolve(relative).normalize();
            return target.startsWith(userDir) ? Optional.of(target) : Optional.empty();
        } catch (InvalidPathException e) {
            return Optional.empty();
        }
    }

    private static String trimSlashes(String path) {
        String trimmed = path.replace('\\', '/');
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }
}
