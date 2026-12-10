package com.djzy.assistant.agentweb.skill;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.*;

import com.djzy.assistant.agentweb.gateway.SkillAttachmentReader;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class SkillScriptRunnerDockerTest {
    @Test void 未被沙箱截断的长输出完整返回() throws Exception {
        assumeDocker();
        var reader = mock(SkillAttachmentReader.class);
        when(reader.read("token", "skill_long")).thenReturn(new SkillAttachmentReader.Attachment(
                1, "long.py", "print('x' * 30000 + 'END')\n".getBytes(StandardCharsets.UTF_8)));
        var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12");
        assertEquals("x".repeat(30000) + "END\n", runner.run("token", "skill_long", "long.py", List.of()));
    }

    @Test void 超时脚本不会一直运行() throws Exception {
        assumeDocker();
        var reader = mock(SkillAttachmentReader.class);
        when(reader.read("token", "skill_timeout")).thenReturn(new SkillAttachmentReader.Attachment(
                1, "slow.py", "import time\ntime.sleep(90)\n".getBytes(StandardCharsets.UTF_8)));
        var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12", Duration.ofSeconds(3));
        long start = System.nanoTime();
        assertThrows(io.agentscope.harness.agent.sandbox.SandboxException.ExecTimeoutException.class,
                () -> runner.run("token", "skill_timeout", "slow.py", List.of()));
        long seconds = java.util.concurrent.TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - start);
        assertTrue(seconds >= 3 && seconds < 60, "超时耗时不符：" + seconds);
    }

    @Test void 容器内存不足时脚本失败而非返回成功() throws Exception {
        assumeDocker();
        var reader = mock(SkillAttachmentReader.class);
        when(reader.read("token", "skill_memory")).thenReturn(new SkillAttachmentReader.Attachment(
                1, "memory.py", "x = bytearray(1200 * 1024 * 1024)\nprint(len(x))\n".getBytes(StandardCharsets.UTF_8)));
        var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12");
        var error = assertThrows(io.agentscope.harness.agent.sandbox.SandboxException.ExecException.class,
                () -> runner.run("token", "skill_memory", "memory.py", List.of()));
        assertTrue(error.getExitCode() == 137 || String.valueOf(error.getStderr()).contains("MemoryError"),
                "并非预期的内存不足：" + error.getExitCode() + " " + error.getStderr());
    }

    @Test void 附件内多脚本在真实容器执行并将参数作为数据传递() throws Exception {
        assumeTrue(commandOk("docker", "version", "--format", "{{.Server.Version}}"), "Docker 不可用");
        assumeTrue(commandOk("docker", "image", "inspect", "doctor-assistant/sandbox-python:3.12"), "缺少 Python 镜像");
        var archive = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(archive)) {
            zip.putNextEntry(new ZipEntry("scripts/main.py"));
            zip.write("import helper,sys\nprint(helper.value())\nprint(sys.argv[1])\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
            zip.putNextEntry(new ZipEntry("scripts/helper.py"));
            zip.write("def value(): return 'HELPER_OK'\n".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        SkillAttachmentReader reader = mock(SkillAttachmentReader.class);
        when(reader.read("token", "skill_demo")).thenReturn(new SkillAttachmentReader.Attachment(1, "scripts.zip", archive.toByteArray()));
        var runner = new SkillScriptRunner(reader, "doctor-assistant/sandbox-python:3.12");
        String output = runner.run("token", "skill_demo", "scripts/main.py", List.of("hello world; 'quoted'"));
        assertTrue(output.contains("HELPER_OK"), output);
        assertTrue(output.contains("hello world; 'quoted'"), output);
        assertThrows(IllegalArgumentException.class, () -> runner.run("token", "skill_demo", "../outside.py", List.of()));
    }

    private static boolean commandOk(String... command) {
        try {
            Process process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
            return process.waitFor() == 0;
        } catch (Exception e) { return false; }
    }

    private static void assumeDocker() {
        assumeTrue(commandOk("docker", "version", "--format", "{{.Server.Version}}"), "Docker 不可用");
        assumeTrue(commandOk("docker", "image", "inspect", "doctor-assistant/sandbox-python:3.12"), "缺少 Python 镜像");
    }
}
