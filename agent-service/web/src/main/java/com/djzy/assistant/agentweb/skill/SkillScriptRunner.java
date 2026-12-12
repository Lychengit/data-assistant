package com.djzy.assistant.agentweb.skill;

import com.djzy.assistant.agentweb.gateway.SkillAttachmentReader;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import com.djzy.assistant.runtime.agentscope.SandboxSettings;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxClientOptions;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 仅运行当前授权附件中的受支持脚本，每次使用独立、无网络的临时容器。 */
public final class SkillScriptRunner {
    public static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(180);

    private static final String LAUNCHER = """
            import base64, json, os, runpy, sys
            data = json.loads(base64.b64decode(sys.argv[1]).decode('utf-8'))
            interpreter = sys.argv[2]
            root = '/workspace/skills/attachment'
            script = os.path.join(root, data['script'])
            os.chdir(os.path.dirname(script))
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
            var settings = new SandboxSettings(true, image, "/workspace", 512L * 1024 * 1024, 1L, null, List.of("skills/"), null);
            var context = settings.toProjectingFilesystemSpec().toSandboxContext(stage);
            // 工具被实际调用才创建容器。普通聊天及知识检索不会经过这里。
            var options = (DockerSandboxClientOptions) context.getClientOptions();
            try (Sandbox sandbox = options.createClient().create(context.getWorkspaceSpec(), context.getSnapshotSpec(), options)) {
                sandbox.start();
                // 解释器来自固定映射，脚本路径和参数在容器内解码后按参数数组传入。
                var result = sandbox.exec(RuntimeContext.empty(),
                        "python3 /workspace/skills/__launcher__.py " + encoded + " " + interpreter, timeoutSeconds);
                if (!result.ok()) throw new IllegalStateException("脚本执行失败");
                // 输出被截断时明确返回失败，避免把缺少末尾内容的结果交给模型当作完整输出。
                if (result.truncated()) throw new ScriptRejected("SCRIPT_OUTPUT_TRUNCATED", "脚本输出被沙箱截断，请缩小结果范围");
                return result.combinedOutput();
            }
        } finally {
            // 容器资源随作用域关闭。最后倒序移除暂存文件，先处理子路径。
            try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
