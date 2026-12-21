package com.djzy.assistant.agentweb.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.LoggerFactory;

/** 每次尝试一个容器。只通过管道传输，宿主不落地输入，不拼接 shell，不使用技能快照。 */
final class AnalysisSandbox {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TMP = ":nosuid,nodev,noexec,size=";
    private final String image;

    AnalysisSandbox(String image) {
        if (image == null || !image.matches("[a-z0-9][a-zA-Z0-9._/:@-]{0,255}"))
            throw new IllegalArgumentException("分析镜像名称无效");
        this.image = image;
    }

    record Output(String summary, String xlsx, String error) {}

    Output run(String execution, Map<String, String> inputs, String code, boolean excel, long deadline, Runnable checkOwner)
            throws Exception {
        String name = "analysis-" + execution;
        byte[] packet = JSON.writeValueAsBytes(Map.of("inputs", inputs, "code", code));
        remaining(deadline);
        Process container = start(List.of("docker", "run", "--pull=never", "--name", name, "--rm", "-i",
                "--network=none", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                "--user=1000:1000", "--cpus=1", "--memory=1g", "--memory-swap=1g", "--pids-limit=64",
                "--ulimit", "nofile=256:256", "--ulimit", "core=0:0", "--log-driver=none",
                "--env", "OPENBLAS_NUM_THREADS=1", "--env", "OMP_NUM_THREADS=1",
                "--tmpfs", "/workspace/input" + TMP + "40m,uid=1000,mode=0755",
                "--tmpfs", "/workspace/analysis" + TMP + "256k,uid=1000,mode=0755",
                "--tmpfs", "/workspace/work" + TMP + "192m,uid=1001,mode=0700",
                "--tmpfs", "/workspace/output" + TMP + "16m,uid=1001,mode=0755",
                "--tmpfs", "/tmp" + TMP + "96m,mode=1777", image));
        try {
            within(deadline, checkOwner, () -> {
                var pipe = container.getOutputStream();
                pipe.write(packet);
                pipe.write('\n');
                pipe.flush();
                if (!"READY".equals(container.inputReader(StandardCharsets.UTF_8).readLine()))
                    throw new IOException();
                return null;
            });
            checkOwner.run();
            String status = exec(name, "1001:1001", "execute", excel, 128, deadline, checkOwner);
            if (!"OK".equals(status)) {
                return new Output(null, null, status.matches(
                        "(KeyError|TypeError|SyntaxError|ValueError|NameError|IndexError|AttributeError|ModuleNotFoundError|ZeroDivisionError|PermissionError|FileNotFoundError|MemoryError):[0-9]{1,6}")
                        ? status : "ScriptError");
            }
            String result = exec(name, "1000:1000", "collect", excel, excel ? 12_000_000 : 65536, deadline, checkOwner);
            if (result.isBlank()) return new Output(null, null, "InvalidOutput");
            return JSON.readValue(result, Output.class);
        } finally {
            stop(container, name);
        }
    }

    private static Process start(List<String> args) throws IOException {
        return new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static String exec(String name, String user, String action, boolean excel, int limit, long deadline,
                               Runnable checkOwner)
            throws Exception {
        remaining(deadline);
        Process child = start(List.of("docker", "exec", "--user", user, name, "python", "-I", "-B",
                "/opt/runner.py", action, excel ? "xlsx" : "summary"));
        try {
            return within(deadline, checkOwner, () -> {
                byte[] bytes = child.getInputStream().readNBytes(limit + 1);
                if (bytes.length > limit) throw new IOException();
                int exit = child.waitFor();
                if (exit == 1 && action.equals("collect")) return "";
                if (exit != 0) throw new IOException();
                return new String(bytes, StandardCharsets.UTF_8);
            });
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static long remaining(long deadline) throws TimeoutException {
        long ms = deadline - System.currentTimeMillis();
        if (ms <= 0) throw new TimeoutException();
        return ms;
    }

    private static <T> T within(long deadline, Runnable checkOwner, Callable<T> io) throws Exception {
        var job = new FutureTask<>(io);
        Thread.startVirtualThread(job);
        try {
            // 长计算期间没有 SSE 事件，仍须发现跨节点停止信号和已失效的轮次。
            for (;;) {
                long wait = Math.min(3000, remaining(deadline));
                try {
                    return job.get(wait, TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    remaining(deadline);
                    checkOwner.run();
                }
            }
        } catch (ExecutionException e) {
            throw new IOException();
        } finally {
            job.cancel(true);
        }
    }

    private static void stop(Process container, String name) throws IOException {
        // 关闭 stdin 会让 PID 1 退出。正常 docker run --rm 返回 0 即可确认退出。
        // 取消时也必须等到删除成功或确认不存在，不凭本机 CLI 进程退出判定。
        var cleanup = new FutureTask<>(() -> {
            Thread.startVirtualThread(() -> {
                try { container.getOutputStream().close(); } catch (IOException ignored) {}
            });
            try {
                if (container.waitFor(2, TimeUnit.SECONDS) && container.exitValue() == 0) return true;
                for (int i = 0; i < 2; i++) {
                    if (removed(List.of("docker", "rm", "-f", name), false)) return true;
                    if (!container.isAlive() && removed(List.of("docker", "ps", "-aq", "--filter",
                            "name=^/" + name + "$"), true)) return true;
                }
                return false;
            } finally {
                if (container.isAlive()) container.destroyForcibly();
            }
        });
        Thread.startVirtualThread(cleanup);
        boolean interrupted = Thread.interrupted();
        try {
            for (;;) {
                try {
                    if (cleanup.get()) return;
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                } catch (ExecutionException e) {
                    break;
                }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        LoggerFactory.getLogger(AnalysisSandbox.class).error("分析容器停止状态未知，禁止交付 execution={}", name);
        throw new IOException();
    }

    private static boolean removed(List<String> args, boolean checkEmpty) throws Exception {
        Process process = start(args);
        try {
            return process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0
                    && (!checkEmpty || process.getInputStream().read() == -1);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
