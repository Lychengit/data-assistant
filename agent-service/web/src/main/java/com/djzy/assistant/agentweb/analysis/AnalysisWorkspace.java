package com.djzy.assistant.agentweb.analysis;

import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 只属于当前同步任务。宿主父目录私有，挂载的子目录仅供容器内普通用户读。 */
final class AnalysisWorkspace implements AutoCloseable {
    static final class Full extends IOException {}

    private static final Logger LOG = LoggerFactory.getLogger(AnalysisWorkspace.class);
    private static final String PREFIX = "da-analysis-task-";
    private static final String LOCK = ".owner";
    private static final Duration RECOVERY_DELAY = Duration.ofMinutes(2);
    // 同一 JVM 不再打开活跃任务的锁文件，避免 POSIX 下关闭另一描述符影响进程持有的锁。
    private static final Set<Path> OWNED = ConcurrentHashMap.newKeySet();
    private final String id = UUID.randomUUID().toString();
    private final FileChannel owner;
    private final FileLock held;
    private boolean possiblyRunning;
    private final Path root;
    private final long quota;
    private final long reserve;
    private final boolean unix;
    private long used;
    private long nextCheck;

    AnalysisWorkspace(long quota, long reserve) throws IOException {
        this.quota = quota;
        this.reserve = reserve;
        var base = base();
        root = base.resolve(PREFIX + id);
        unix = base.getFileSystem().supportedFileAttributeViews().contains("posix");
        OWNED.add(root);
        try {
            if (unix) Files.createDirectory(root, PosixFilePermissions.asFileAttribute(
                    PosixFilePermissions.fromString("rwx------")));
            else Files.createDirectory(root);
        } catch (IOException | RuntimeException e) {
            OWNED.remove(root);
            throw e;
        }
        try {
            owner = FileChannel.open(root.resolve(LOCK), StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (IOException e) {
            remove(root);
            OWNED.remove(root);
            throw e;
        }
        try {
            held = owner.lock();
        } catch (IOException e) {
            owner.close();
            remove(root);
            OWNED.remove(root);
            throw e;
        }
        try {
            account(0);
        } catch (IOException e) {
            close();
            throw e;
        }
    }

    private static Path base() throws IOException {
        return Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
    }

    String id() { return id; }

    void launchingContainer() throws IOException {
        // 若执行进程在 Docker 接收请求时退出，给尚在进行的容器创建留出时间。
        Files.setLastModifiedTime(root.resolve(LOCK), FileTime.from(Instant.now()));
        possiblyRunning = true;
    }

    void containerStopped() { possiblyRunning = false; }

    Path directory(String name) throws IOException {
        var path = Files.createDirectory(root.resolve(name));
        if (unix) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxr-xr-x"));
        return path;
    }

    /** 父目录仍由平台私有持有；只将当前执行的子目录挂入沙箱。 */
    void writableDirectory(String name) throws IOException {
        if (!name.matches("(?:work|output)-[0-9a-f-]{36}")) throw new SecurityException();
        var path = Files.createDirectory(root.resolve(name));
        if (unix) Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("rwxrwxrwx"));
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
        long total = used + bytes;
        if (total >= nextCheck) {
            if (Files.getFileStore(root).getUsableSpace() - (8L << 20) < reserve) throw new Full();
            nextCheck = total + (8L << 20);
        }
        used = total;
    }

    void discardPart(Path file) throws IOException {
        long length = Files.size(file);
        Files.delete(file);
        used -= length;
        nextCheck = Math.min(nextCheck, used + (8L << 20));
    }

    void discardInputs(String directory) {
        Path dir = root.resolve(directory);
        if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return;
        try (var entries = Files.newDirectoryStream(dir)) {
            for (Path file : entries) discardPart(file);
        } catch (IOException e) {
            LOG.warn("分析输入将在任务结束时重新回收 workspace={} directory={}", id, directory, e);
            return;
        }
        try {
            Files.deleteIfExists(dir);
        } catch (IOException e) {
            LOG.warn("分析目录将在任务结束时重新回收 workspace={} directory={}", id, directory, e);
        }
    }

    void discard(String dir) {
        remove(root.resolve(dir));
    }

    @Override public void close() {
        if (!owner.isOpen()) return;
        try (owner; held) {
            if (possiblyRunning) return;
            removeContents(root);
        } catch (IOException e) {
            LOG.warn("分析临时文件延后清理 workspace={}", id, e);
            return;
        } finally {
            OWNED.remove(root);
        }
        removeEmptyWorkspace(root);
    }

    static synchronized void recoverOrphans() throws IOException {
        var cutoff = FileTime.from(Instant.now().minus(RECOVERY_DELAY));
        try (var dirs = Files.newDirectoryStream(base(), PREFIX + "*")) {
            for (Path dir : dirs) {
                String id = dir.getFileName().toString().substring(PREFIX.length());
                if (OWNED.contains(dir) || !id.matches("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                        || !Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) continue;
                try {
                    if (dir.equals(dir.toRealPath())) recover(dir, id, cutoff);
                } catch (NoSuchFileException ignored) {
                    // 也可能由任务线程或另一个本机实例刚刚回收。
                } catch (IOException e) {
                    LOG.warn("分析临时文件回收未完成 workspace={}", id, e);
                }
            }
        }
    }

    private static void recover(Path dir, String id, FileTime cutoff) throws IOException {
        Path lock = dir.resolve(LOCK);
        if (Files.notExists(lock, LinkOption.NOFOLLOW_LINKS)) {
            // 进程可能在创建目录后、写入锁文件前退出。此时只能删除已过宽限期的空目录。
            if (Files.getLastModifiedTime(dir, LinkOption.NOFOLLOW_LINKS).compareTo(cutoff) <= 0) {
                try {
                    Files.deleteIfExists(dir);
                } catch (DirectoryNotEmptyException ignored) {}
            }
            return;
        }
        if (!Files.isRegularFile(lock, LinkOption.NOFOLLOW_LINKS)
                || Files.getLastModifiedTime(lock, LinkOption.NOFOLLOW_LINKS).compareTo(cutoff) > 0) return;
        try (var channel = FileChannel.open(lock, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var ownership = channel.tryLock()) {
            if (ownership == null || !AnalysisSandbox.removeOrphan(id)) return;
            removeContents(dir);
        } catch (OverlappingFileLockException | NoSuchFileException ignored) {
            return;
        }
        if (removeEmptyWorkspace(dir)) LOG.info("已回收分析临时文件 workspace={}", id);
    }

    private static void removeContents(Path dir) throws IOException {
        try (var entries = Files.list(dir)) {
            for (Path entry : entries.toList()) {
                if (!LOCK.equals(entry.getFileName().toString())) deleteTree(entry);
            }
        }
    }

    private static boolean removeEmptyWorkspace(Path dir) {
        try {
            Files.deleteIfExists(dir.resolve(LOCK));
            Files.deleteIfExists(dir);
            return true;
        } catch (IOException e) {
            LOG.warn("分析临时目录将在巡检中重试清理 workspace={}", dir.getFileName(), e);
            return false;
        }
    }

    private static void remove(Path dir) {
        for (int attempt = 0; attempt < 3; attempt++) {
            if (Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) return;
            try {
                deleteTree(dir);
                return;
            } catch (IOException | java.io.UncheckedIOException ignored) {
                java.util.concurrent.locks.LockSupport.parkNanos(50_000_000);
            }
        }
        LOG.error("分析临时目录清理失败 {}", dir.getFileName());
    }

    private static void deleteTree(Path dir) throws IOException {
        try (var paths = Files.walk(dir)) {
            for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
        } catch (java.io.UncheckedIOException e) {
            throw e.getCause();
        }
    }
}
