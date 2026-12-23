package com.djzy.assistant.agentweb.analysis;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import org.slf4j.LoggerFactory;

/** 只属于当前同步任务。宿主父目录私有，挂载的子目录仅供容器内普通用户读。 */
final class AnalysisWorkspace implements AutoCloseable {
    static final class Full extends IOException {}
    private final Path root;
    private final long quota;
    private final long reserve;
    private final boolean unix;
    private long used;
    private long nextCheck;

    AnalysisWorkspace(long quota, long reserve) throws IOException {
        this.quota = quota;
        this.reserve = reserve;
        root = Files.createTempDirectory("da-analysis-").toRealPath();
        unix = root.getFileSystem().supportedFileAttributeViews().contains("unix");
        try {
            if (unix) Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
            account(0);
            directory("input");
            directory("context");
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    Path directory(String name) throws IOException {
        var path = Files.createDirectory(root.resolve(name));
        if (unix) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
        return path;
    }

    Path mount(String name) throws IOException {
        var dir = root.resolve(name);
        if (!root.equals(dir.getParent()) || dir.toString().contains(",") || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)
                || !dir.equals(dir.toRealPath())) throw new SecurityException();
        try (var entries = Files.list(dir)) {
            for (var it = entries.iterator(); it.hasNext();) {
                var file = it.next();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || !file.equals(file.toRealPath())
                        || (unix && !Integer.valueOf(1).equals(Files.getAttribute(file, "unix:nlink"))))
                    throw new SecurityException();
            }
        }
        return dir;
    }

    Path file(String dir, String name) {
        return root.resolve(dir).resolve(name);
    }

    OutputStream create(Path file) throws IOException {
        if (!root.equals(file.getParent().getParent()) || !file.normalize().equals(file)) throw new SecurityException();
        var out = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
        try {
            if (unix) Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
        } catch (IOException e) {
            out.close();
            throw e;
        }
        return new FilterOutputStream(out) {
            @Override public void write(int b) throws IOException {
                account(1);
                out.write(b);
            }

            @Override public void write(byte[] b, int off, int len) throws IOException {
                account(len);
                out.write(b, off, len);
            }
        };
    }

    private void account(int bytes) throws IOException {
        if (Thread.currentThread().isInterrupted()) throw new java.io.InterruptedIOException();
        if (bytes > quota - used) throw new Full();
        used += bytes;
        if (used >= nextCheck) {
            if (Files.getFileStore(root).getUsableSpace() - (8L << 20) < reserve) throw new Full();
            nextCheck = used + (8L << 20);
        }
    }

    void discard(String dir) {
        remove(root.resolve(dir));
    }

    @Override public void close() {
        remove(root);
    }

    private static void remove(Path dir) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return;
            try (var paths = Files.walk(dir)) {
                for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
                return;
            } catch (IOException | java.io.UncheckedIOException ignored) {
                java.util.concurrent.locks.LockSupport.parkNanos(50_000_000);
            }
        }
        LoggerFactory.getLogger(AnalysisWorkspace.class).error("分析临时目录清理失败，需清理 {}", dir.getFileName());
    }
}
