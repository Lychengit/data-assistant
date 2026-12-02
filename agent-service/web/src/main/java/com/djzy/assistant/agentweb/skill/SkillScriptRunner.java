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
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/** 仅运行当前授权附件中的 Python 文件；每次使用独立、无网络的临时容器。 */
public final class SkillScriptRunner {
    private static final String LAUNCHER = """
            import base64, json, os, runpy, sys
            data = json.loads(base64.b64decode(sys.argv[1]).decode('utf-8'))
            root = '/workspace/skills/attachment'
            script = os.path.join(root, data['script'])
            os.chdir(os.path.dirname(script))
            sys.path.insert(0, os.path.dirname(script))
            sys.argv = [script] + data['args']
            runpy.run_path(script, run_name='__main__')
            """;
    private final SkillAttachmentReader reader;
    private final String image;
    private final ObjectMapper mapper = new ObjectMapper();

    public SkillScriptRunner(SkillAttachmentReader reader, String image) {
        this.reader = reader;
        this.image = image;
    }

    public String run(String token, String code, String script, List<String> args) throws Exception {
        if (script == null || args == null || args.size() > 50 || args.stream().anyMatch(a -> a == null || a.length() > 4000))
            throw new IllegalArgumentException("脚本参数无效");
        var attachment = reader.read(token, code);
        var contents = new SkillScriptArchive().inspect(attachment.filename(), attachment.bytes()).files();
        if (!script.toLowerCase(java.util.Locale.ROOT).endsWith(".py") || !contents.containsKey(script))
            throw new IllegalArgumentException("脚本不属于当前技能附件");
        Path stage = Files.createTempDirectory("data-assistant-skill-");
        try {
            Path skills = stage.resolve("skills");
            Path root = skills.resolve("attachment");
            for (var entry : contents.entrySet()) {
                Path target = root.resolve(entry.getKey()).normalize();
                if (!target.startsWith(root)) throw new IllegalArgumentException("脚本路径无效");
                Files.createDirectories(target.getParent());
                Files.write(target, entry.getValue());
            }
            Files.writeString(skills.resolve("__launcher__.py"), LAUNCHER, StandardCharsets.UTF_8);
            String encoded = Base64.getEncoder().encodeToString(mapper.writeValueAsBytes(Map.of("script", script, "args", args)));
            if (encoded.length() > 16000) throw new IllegalArgumentException("脚本参数过长");
            var settings = new SandboxSettings(true, image, "/workspace", 512L * 1024 * 1024, 1L, null, List.of("skills/"), null);
            var context = settings.toProjectingFilesystemSpec().toSandboxContext(stage);
            var options = (DockerSandboxClientOptions) context.getClientOptions();
            try (Sandbox sandbox = options.createClient().create(context.getWorkspaceSpec(), context.getSnapshotSpec(), options)) {
                sandbox.start();
                var result = sandbox.exec(RuntimeContext.empty(), "python3 /workspace/skills/__launcher__.py " + encoded, 60);
                if (!result.ok()) throw new IllegalStateException("脚本执行失败");
                if (result.truncated()) throw new IllegalStateException("脚本输出被沙箱截断，请缩小结果范围");
                return result.combinedOutput();
            }
        } finally {
            try (var paths = Files.walk(stage)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
            }
        }
    }
}
