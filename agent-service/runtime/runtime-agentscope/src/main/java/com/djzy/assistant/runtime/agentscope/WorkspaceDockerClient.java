package com.djzy.assistant.runtime.agentscope;

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.WorkspaceMountSupport;
import io.agentscope.harness.agent.sandbox.WorkspaceSpec;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandbox;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClient;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import java.io.InputStream;
import java.util.regex.Pattern;

/** beta2 会把整个 tar 读入 Agent 堆。先在容器内用相同的排除项核算大小，再交回 SDK 归档。 */
public final class WorkspaceDockerClient extends DockerSandboxClient {
    private static final Pattern TOTAL = Pattern.compile("(?m)^Total bytes written: ([0-9]+)\\b");
    private final long maxBytes;

    public WorkspaceDockerClient(long maxBytes) {
        if (maxBytes <= 0) throw new IllegalArgumentException("沙箱快照容量须大于零");
        this.maxBytes = maxBytes;
    }

    public static final class WorkspaceTooLargeException extends IllegalStateException {
        public WorkspaceTooLargeException(long maxBytes) {
            super("工作区超过快照容量限制（" + maxBytes + " 字节），本次文件未保存");
        }
    }

    @Override
    public Sandbox create(WorkspaceSpec workspace, SandboxSnapshotSpec snapshot, DockerSandboxClientOptions options) {
        // 让 SDK 构造状态（含随机容器编号、资源限制及快照客户端），此时还没有启动容器。
        return checked(super.create(workspace, snapshot, options));
    }

    @Override
    public Sandbox resume(SandboxState state) {
        return checked(super.resume(state));
    }

    private Sandbox checked(Sandbox sandbox) {
        return new DockerSandbox((DockerSandboxState) sandbox.getState()) {
            @Override
            protected InputStream doPersistWorkspace() throws Exception {
                // GNU tar 写 /dev/null 时只计算归档长度，包含目录、文件头、填充及稀疏文件的逻辑长度。
                StringBuilder size = new StringBuilder("LC_ALL=C tar --totals");
                for (String arg : WorkspaceMountSupport.tarExcludeArgsForBindMounts(getState().getWorkspaceSpec())) {
                    size.append(' ').append(quote(arg));
                }
                size.append(" -cf /dev/null -C ").append(quote(getWorkspaceRoot())).append(" . 2>&1");
                var result = exec(RuntimeContext.empty(), size.toString(), 30);
                var total = TOTAL.matcher(result.stdout());
                if (!result.ok() || result.truncated() || !total.find()) {
                    throw new IllegalStateException("无法核对沙箱工作区大小，请检查镜像中的 GNU tar");
                }
                if (Long.parseLong(total.group(1)) > maxBytes) throw new WorkspaceTooLargeException(maxBytes);
                return super.doPersistWorkspace();
            }
        };
    }

    private static String quote(String arg) {
        return "'" + arg.replace("'", "'\\''") + "'";
    }
}
