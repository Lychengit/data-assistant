package com.djzy.assistant.agentweb.analysis;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.ArrayList;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.OutputStream;
import java.util.Map;
import java.util.HashSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.LoggerFactory;

/** 每次尝试一个容器。只读挂载本次输入，通过管道收取结果，不拼接 shell，不使用技能快照。 */
final class AnalysisSandbox {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String WORKSPACE_LABEL = "com.djzy.analysis.workspace";
    private static final String TMP = ":nosuid,nodev,noexec,size=";
    private final String image;

    AnalysisSandbox(String image) {
        if (image == null || !image.matches("[a-z0-9][a-zA-Z0-9._/:@-]{0,255}"))
            throw new IllegalArgumentException("分析镜像名称无效");
        this.image = image;
    }

    record FileOutput(String name, String file) {}
    record Output(List<FileOutput> files, String error) {}
    private record Header(long summaryBytes, int fileCount) {}
    private record FileHeader(String name, long size) {}

    Output run(String execution, AnalysisWorkspace workspace, List<String> previous, String manifest, List<String> inputs,
               String resultId, String code, boolean files, long deadline, Runnable checkOwner) throws Exception {
        String name = "analysis-" + execution;
        var mounts = new ArrayList<>(List.of("input"));
        mounts.addAll(inputs);
        for (String result : previous) mounts.add("previous/" + result);
        byte[] packet = JSON.writeValueAsBytes(Map.of("mounts", mounts, "code", code));
        remaining(deadline);
        String work = "work-" + execution;
        String output = "output-" + execution;
        workspace.writableDirectory(work);
        workspace.writableDirectory(output);
        var args = new ArrayList<>(List.of("docker", "run", "--pull=never", "--name", name, "--rm", "-i",
                "--label", WORKSPACE_LABEL + "=" + workspace.id(),
                "--network=none", "--read-only", "--cap-drop=ALL", "--security-opt=no-new-privileges",
                "--user=1000:1000", "--cpus=1", "--memory=1g", "--memory-swap=1g", "--pids-limit=64",
                "--ulimit", "nofile=256:256", "--ulimit", "core=0:0", "--log-driver=none",
                "--env", "OPENBLAS_NUM_THREADS=1", "--env", "OMP_NUM_THREADS=1", "--env", "TMPDIR=/workspace/work",
                "--tmpfs", "/workspace/analysis" + TMP + "256k,uid=1000,mode=0755",
                "--tmpfs", "/tmp" + TMP + "96m,mode=1777"));
        mountWritable(args, workspace, work, "work");
        mountWritable(args, workspace, output, "output");
        mount(args, workspace, manifest, "input");
        for (String input : inputs) mount(args, workspace, input, input);
        for (String result : previous) mount(args, workspace, result, "previous/" + result);
        args.add(image);
        workspace.launchingContainer();
        Process container = start(args);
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
            String status = execute(name, deadline, checkOwner);
            if (!"OK".equals(status)) {
                return new Output(List.of(), status.matches(
                        "(KeyError|TypeError|SyntaxError|ValueError|NameError|IndexError|AttributeError|ModuleNotFoundError|ZeroDivisionError|PermissionError|FileNotFoundError|MemoryError):[0-9]{1,6}")
                        ? status : "ScriptError");
            }
            return collect(name, workspace, resultId, files, deadline, checkOwner);
        } finally {
            stop(container, name);
            workspace.containerStopped();
            workspace.discard(work);
            workspace.discard(output);
        }
    }

    private static Process start(List<String> args) throws IOException {
        return new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.DISCARD).start();
    }

    private static void mount(List<String> args, AnalysisWorkspace workspace, String source, String dest) throws IOException {
        args.add("--mount");
        args.add("type=bind,src=" + workspace.mount(source) + ",dst=/workspace/" + dest
                + ",readonly,bind-recursive=disabled");
    }

    private static void mountWritable(List<String> args, AnalysisWorkspace workspace, String source, String dest) throws IOException {
        args.add("--mount");
        args.add("type=bind,src=" + workspace.mount(source) + ",dst=/workspace/" + dest + ",bind-recursive=disabled");
    }

    private static String execute(String name, long deadline, Runnable checkOwner) throws Exception {
        remaining(deadline);
        Process child = start(List.of("docker", "exec", "--user", "1001:1001", name, "python", "-I", "-B",
                "/opt/runner.py", "execute"));
        try {
            return within(deadline, checkOwner, () -> {
                byte[] bytes = child.getInputStream().readNBytes(129);
                if (bytes.length > 128 || child.waitFor() != 0) return "ScriptError";
                return new String(bytes, StandardCharsets.UTF_8);
            });
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static Output collect(String name, AnalysisWorkspace workspace, String id, boolean expectsFiles, long deadline,
                                  Runnable checkOwner) throws Exception {
        remaining(deadline);
        Process child = new ProcessBuilder(List.of("docker", "exec", "--user", "1000:1000", name, "python", "-I", "-B",
                "/opt/runner.py", "collect", expectsFiles ? "files" : "summary")).start();
        try {
            return within(deadline, checkOwner, () -> {
                var in = new DataInputStream(child.getInputStream());
                try {
                    int size = in.readInt();
                    if (size <= 0 || size > 256) throw new IOException();
                    byte[] raw = in.readNBytes(size);
                    if (raw.length != size) throw new EOFException();
                    var header = JSON.readValue(raw, Header.class);
                    if (header.summaryBytes() <= 0 || header.summaryBytes() > 256L * 1024 * 1024
                            || header.fileCount() < 0 || header.fileCount() > 32
                            || (expectsFiles ? header.fileCount() == 0 : header.fileCount() != 0)) throw new IOException();
                    try (var out = workspace.create(workspace.file(id, "result.json"))) {
                        copyExactly(in, out, header.summaryBytes());
                    }
                    var files = new ArrayList<FileOutput>();
                    var names = new HashSet<String>();
                    if (header.fileCount() > 0) {
                        String dir = "artifact-" + id;
                        workspace.directory(dir);
                        for (int i = 0; i < header.fileCount(); i++) {
                            int itemSize = in.readInt();
                            if (itemSize <= 0 || itemSize > 4096) throw new IOException();
                            byte[] item = in.readNBytes(itemSize);
                            if (item.length != itemSize) throw new EOFException();
                            var file = JSON.readValue(item, FileHeader.class);
                            if (file.name() == null || file.name().length() > 150
                                    || !file.name().matches("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]*\\.(?i:xlsx|csv)")
                                    || !names.add(file.name()) || file.size() <= 0) throw new IOException();
                            String stored = "f" + i;
                            try (var out = workspace.create(workspace.file(dir, stored))) {
                                copyExactly(in, out, file.size());
                            }
                            files.add(new FileOutput(file.name(), stored));
                        }
                    }
                    if (in.read() == -1 && child.waitFor() == 0) return new Output(List.copyOf(files), null);
                } catch (EOFException ignored) {}
                byte[] error = child.getErrorStream().readNBytes(129);
                String status = new String(error, StandardCharsets.UTF_8).strip();
                return new Output(List.of(), "InvalidOutput");
            });
        } finally {
            if (child.isAlive()) child.destroyForcibly();
        }
    }

    private static void copyExactly(DataInputStream in, OutputStream out, long size) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        while (size > 0) {
            int count = in.read(buffer, 0, (int) Math.min(buffer.length, size));
            if (count < 0) throw new EOFException();
            if (count == 0) throw new IOException("分析输出未前进");
            out.write(buffer, 0, count);
            size -= count;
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
            if (e.getCause() instanceof AnalysisWorkspace.Full full) throw full;
            throw new IOException(e.getCause());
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

    static boolean removeOrphan(String id) throws IOException {
        String before = listedOrphans(id);
        if (before.isEmpty()) return true;
        for (String container : before.lines().toList()) {
            if (!container.matches("[0-9a-f]{64}")) throw new IOException("分析容器标识无效");
            try {
                removed(List.of("docker", "rm", "-f", container), false);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("分析容器回收中断", e);
            }
        }
        // Docker 不可达、命令失败或移除未完成时保留文件，等待下一次巡检。
        return listedOrphans(id).isEmpty();
    }

    private static String listedOrphans(String id) throws IOException {
        var list = start(List.of("docker", "ps", "-aq", "--no-trunc", "--filter", "label=" + WORKSPACE_LABEL + "=" + id));
        try {
            if (!list.waitFor(2, TimeUnit.SECONDS) || list.exitValue() != 0)
                throw new IOException("无法确认分析容器状态");
            return new String(list.getInputStream().readAllBytes(), StandardCharsets.UTF_8).strip();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("分析容器查询中断", e);
        } finally {
            if (list.isAlive()) list.destroyForcibly();
        }
    }

    private static boolean removed(List<String> args, boolean checkEmpty) throws IOException, InterruptedException {
        Process process = start(args);
        try {
            return process.waitFor(2, TimeUnit.SECONDS) && process.exitValue() == 0
                    && (!checkEmpty || process.getInputStream().read() == -1);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
    }
}
