package com.djzy.assistant.agentweb.skill;

import com.djzy.assistant.agentweb.gateway.SkillAttachmentReader;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import com.djzy.assistant.runtime.agentscope.SandboxSettings;
import com.djzy.assistant.runtime.agentscope.SandboxWorkspace;
import com.djzy.assistant.runtime.agentscope.WorkspaceDockerClient;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxException;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import io.agentscope.harness.agent.sandbox.layout.BindMountEntry;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/** 仅运行当前授权附件中的受支持脚本，每次使用独立、无网络的临时容器。 */
public final class SkillScriptRunner {
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(180);

    private static final String LAUNCHER = """
            import base64, json, os, runpy, sys
            data = json.loads(base64.b64decode(sys.argv[1]).decode('utf-8'))
            interpreter = sys.argv[2]
            root = '/workspace/skills/attachment'
            script = os.path.join(root, data['script'])
            os.chdir('/workspace' if sys.argv[3] == 'session' else os.path.dirname(script))
            if interpreter == 'python3':
                sys.path.insert(0, os.path.dirname(script))
                sys.argv = [script] + data['args']
                runpy.run_path(script, run_name='__main__')
            else:
                os.execvp(interpreter, [interpreter, script, *data['args']])
            """;
    private final SkillAttachmentReader reader;
    private final String image;
    private final int timeoutSeconds;
    private final ObjectMapper mapper = new ObjectMapper();

    public record ScriptEntry(String path, String interpreter) {}

    public static final class ScriptRejected extends IllegalArgumentException {
        private final String code;
        ScriptRejected(String code, String message) { super(message); this.code = code; }
        public String code() { return code; }
    }

    public SkillScriptRunner(SkillAttachmentReader reader, String image) {
        this(reader, image, DEFAULT_TIMEOUT);
    }

    public SkillScriptRunner(SkillAttachmentReader reader, String image, Duration timeout) {
        long seconds = timeout.getSeconds();
        if (seconds < 1 || seconds > Integer.MAX_VALUE || timeout.getNano() != 0) {
            throw new IllegalArgumentException("agent-service.skill-script.timeout 必须为正整秒");
        }
        this.reader = reader;
        this.image = image;
        this.timeoutSeconds = (int) seconds;
    }

    public String run(String token, String code, String script, List<String> args) throws Exception {
        return run(token, code, script, args, null);
    }

    public List<ScriptEntry> entries(String token, String code, long revision) {
        var attachment = reader.read(token, code, revision);
        return new SkillScriptArchive().inspect(attachment.filename(), attachment.bytes()).files().keySet().stream()
                .sorted().flatMap(path -> SkillScriptArchive.interpreterFor(path).stream()
                        .map(interpreter -> new ScriptEntry(path, interpreter))).toList();
    }

    public String run(String token, String code, String script, List<String> args, Long revision) throws Exception {
        return run(token, code, script, args, revision, null);
    }

    /** 先复核发布版本和执行入口，再使用平台给出的会话快照。模型参数不参与选择工作区。 */
    public String run(String token, String code, String script, List<String> args, Long revision,
                      Supplier<SandboxWorkspace.Save> snapshot) throws Exception {
        if (script == null || args == null || args.size() > 50 || args.stream().anyMatch(a -> a == null || a.length() > 4000))
            throw new ScriptRejected("SCRIPT_ARGUMENTS_INVALID", "脚本最多接收 50 个字符串参数，每项最多 4000 个字符");
        // 下载前通过网关复核用户可用技能和最新发布附件。
        var attachment = revision == null ? reader.read(token, code) : reader.read(token, code, revision);
        // 按档案规则检查内容。只有当前附件内的文件能成为本次执行入口。
        var contents = new SkillScriptArchive().inspect(attachment.filename(), attachment.bytes()).files();
        if (!contents.containsKey(script))
            throw new ScriptRejected("SCRIPT_ENTRY_INVALID", "请从当前技能详情提供的脚本入口中选择");
        String interpreter = SkillScriptArchive.interpreterFor(script)
                .orElseThrow(() -> new ScriptRejected("SCRIPT_ENTRY_INVALID", "脚本类型不受支持"));
        String encoded = Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(Map.of("script", script, "args", args)));
        if (encoded.length() > 16000) throw new ScriptRejected("SCRIPT_ARGUMENTS_INVALID", "参数编码后超过 16000 字符，请减少输入");
        // 每次执行使用独立暂存目录，容器只挂入本次准备的工作区。
        Path stage = Files.createTempDirectory("data-assistant-skill-");
        try {
            Path skills = stage.resolve("skills");
            Path root = skills.resolve("attachment");
            for (var entry : contents.entrySet()) {
                // 归一化后仍要检查路径属于附件根目录，约束压缩包里的文件落点。
                Path target = root.resolve(entry.getKey()).normalize();
                if (!target.startsWith(root)) throw new IllegalArgumentException("脚本路径无效");
                Files.createDirectories(target.getParent());
                Files.write(target, entry.getValue());
            }
            Files.writeString(skills.resolve("__launcher__.py"), LAUNCHER, StandardCharsets.UTF_8);
            return execute(stage, encoded, interpreter, snapshot);
        } finally {
            // 容器资源随作用域关闭。最后倒序移除暂存文件，先处理子路径。
            try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }

    private String execute(Path stage, String encoded, String interpreter, Supplier<SandboxWorkspace.Save> snapshot)
            throws Exception {
        SandboxWorkspace.Save save;
        try {
            save = snapshot == null ? null : Objects.requireNonNull(snapshot.get());
        } catch (RuntimeException failure) {
            throw workspaceFailure(failure, "SKILL_WORKSPACE_START_FAILED", "脚本未执行，", "无法读取工作区信息");
        }
        boolean persistent = save != null;
        var settings = new SandboxSettings(true, image, "/workspace", 512L * 1024 * 1024, 1L, null, List.of("skills/"), null);
        var context = (persistent ? settings.toFilesystemSpec() : settings.toProjectingFilesystemSpec()).toSandboxContext(stage);
        var workspace = context.getWorkspaceSpec();
        if (persistent) {
            // AgentScope 归档时排除挂载目录。每次只挂载刚通过授权的代码，旧快照不能替换启动器或脚本。
            var code = new BindMountEntry();
            code.setHostPath(stage.resolve("skills").toRealPath().toString());
            code.setReadOnly(true);
            code.setEphemeral(true);
            workspace.setEntries(Map.of("skills", code));
        }
        var options = (DockerSandboxClientOptions) context.getClientOptions();
        var sandbox = persistent
                ? new WorkspaceDockerClient(save.maxBytes()).create(workspace, save, options)
                : options.createClient().create(workspace, context.getSnapshotSpec(), options);
        // SDK 的 close() 吞掉保存异常。只在确认脚本已结束后调用一次 stop()，所有路径最终销毁容器。
        try (AutoCloseable cleanup = sandbox::shutdown) {
            try {
                sandbox.start();
            } catch (Exception failure) {
                if (!persistent) throw failure;
                throw workspaceFailure(failure, "SKILL_WORKSPACE_START_FAILED", "脚本未执行，", "沙箱启动或工作区恢复失败");
            }

            // 解释器来自固定映射。路径和参数由容器内的启动器解码，不拼入 Shell 命令。
            String command = "python3 /workspace/skills/__launcher__.py " + encoded + " " + interpreter
                    + (persistent ? " session" : " once");
            ExecResult result;
            try {
                result = sandbox.exec(RuntimeContext.empty(), command, timeoutSeconds);
            } catch (SandboxException.ExecException failure) {
                // 非零退出也可以保留半成品。超时或通信中断时无法确认文件已停止写入，不能覆盖旧快照。
                if (persistent && !failure.isTimedOut() && failure.getExitCode() > 0
                        && !Thread.currentThread().isInterrupted()) saveWorkspace(sandbox, save, false);
                throw failure;
            }
            if (persistent) saveWorkspace(sandbox, save, result.ok());
            if (!result.ok()) throw new IllegalStateException("脚本执行失败");
            if (result.truncated()) throw new ScriptRejected("SCRIPT_OUTPUT_TRUNCATED", "脚本输出被沙箱截断，请缩小结果范围");
            return result.combinedOutput();
        }
    }

    private static void saveWorkspace(Sandbox sandbox, SandboxWorkspace.Save save, boolean succeeded) {
        try {
            sandbox.stop();
            save.verifySaved();
        } catch (Exception failure) {
            String status = succeeded ? "脚本已执行成功，" : "脚本执行失败，";
            throw workspaceFailure(failure, "SKILL_WORKSPACE_SAVE_FAILED", status, "未能确认工作区已保存");
        }
    }

    /** SDK 可能包装存储异常。只返回平台定义的错误信息，不把底层存储参数或脚本内容交给模型。 */
    private static ScriptRejected workspaceFailure(Exception failure, String code, String status, String message) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof WorkspaceDockerClient.WorkspaceTooLargeException limit) {
                code = "SKILL_WORKSPACE_TOO_LARGE";
                message = limit.getMessage();
                break;
            }
            if (cause instanceof ScriptRejected known) {
                code = known.code();
                message = known.getMessage();
                break;
            }
        }
        var error = new ScriptRejected(code, status + message);
        error.initCause(failure);
        return error;
    }
}
