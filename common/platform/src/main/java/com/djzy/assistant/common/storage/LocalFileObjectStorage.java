package com.djzy.assistant.common.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.UserDefinedFileAttributeView;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Stream;

/**
 * 文件系统实现（本机开发 / 单副本）。
 *
 * <p>**多副本部署不能用它**：每个实例只看得见自己的磁盘，换实例就找不到文件了——
 * 多副本请用 S3 兼容实现（`object-storage.provider=s3`）。
 *
 * <p>目录布局就是 {@code <root>/<key>}，key 里的 {@code /} 自然变成子目录。
 */
public final class LocalFileObjectStorage implements ObjectStorage {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(LocalFileObjectStorage.class);
    private final Path root;
    private static final String TEMP_DIR = ".assistant-upload-staging";
    private static final String OWNER_ATTRIBUTE = "da-report-owner";
    private static final Set<Path> ACTIVE_STAGING = ConcurrentHashMap.newKeySet();

    public LocalFileObjectStorage(Path root) {
        Path directory = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(directory);
            this.root = directory.toRealPath();
        } catch (IOException e) {
            throw new UnavailableException("对象存储目录不可用：" + directory, e);
        }
    }

    @Override
    public boolean putIfAbsent(String key, byte[] content) {
        if (content == null) throw new IllegalArgumentException("对象内容不能为空");
        return putStreamIfAbsent(key, new java.io.ByteArrayInputStream(content), content.length);
    }

    @Override
    public Optional<byte[]> get(String key) {
        try {
            return Optional.of(Files.readAllBytes(resolve(key)));
        } catch (IOException e) {
            if (e instanceof java.nio.file.NoSuchFileException) {
                return Optional.empty();
            }
            throw new UnavailableException("对象读取失败：" + key, e);
        }
    }

    @Override
    public boolean putStreamIfAbsent(String key, InputStream content, long length) {
        return putStream(key, content, length, null);
    }

    @Override
    public boolean putOwnedStreamIfAbsent(String key, InputStream content, long length, String owner) {
        if (owner == null || !owner.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("归属标记无效");
        return putStream(key, content, length, owner);
    }

    private boolean putStream(String key, InputStream content, long length, String owner) {
        if (content == null || length < 0) throw new IllegalArgumentException("对象流及长度无效");
        Path target = resolve(key);
        Path temp = null;
        try {
            Files.createDirectories(target.getParent());
            Path staging = root.resolve(TEMP_DIR);
            Files.createDirectories(staging);
            temp = Files.createTempFile(staging, "upload-", ".tmp");
            ACTIVE_STAGING.add(temp);
            if (owner != null) writeOwner(temp, owner);
            try (var channel = FileChannel.open(temp, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
                 var lock = channel.lock()) {
                var out = Channels.newOutputStream(channel);
                byte[] buffer = new byte[64 * 1024];
                long remaining = length;
                while (remaining > 0) {
                    int read = content.read(buffer, 0, (int) Math.min(buffer.length, remaining));
                    if (read < 0) throw new IOException("对象长度小于声明长度");
                    if (read == 0) throw new IOException("对象流没有进展");
                    out.write(buffer, 0, read);
                    remaining -= read;
                }
                if (content.read() != -1) throw new IOException("对象长度超过声明长度");
                // 原子建立目标硬链接；不能用 ATOMIC_MOVE，因为某些系统会覆盖已存在的目标。
                try { Files.createLink(target, temp); }
                catch (FileAlreadyExistsException e) { return false; }
                return true;
            }
        } catch (IOException | UnsupportedOperationException e) {
            throw new UnavailableException("对象流写入失败：" + key, e);
        } finally {
            if (temp != null) {
                ACTIVE_STAGING.remove(temp);
                try { Files.deleteIfExists(temp); }
                catch (IOException e) { log.warn("临时上传文件清理失败，需清理暂存目录", e); }
            }
        }
    }

    private static void writeOwner(Path file, String owner) {
        try {
            var view = Files.getFileAttributeView(file, UserDefinedFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) return;
            byte[] value = owner.getBytes(StandardCharsets.US_ASCII);
            if (view.write(OWNER_ATTRIBUTE, ByteBuffer.wrap(value)) != value.length)
                throw new IOException("归属标记写入不完整");
        } catch (IOException | UnsupportedOperationException e) {
            // 文件系统不支持归属属性时保留写入能力，无法确定归属的对象由回收器保守保留。
            log.warn("文件系统无法记录附件归属标记，异常上传将保留待核查");
        }
    }

    @Override
    public Ownership ownership(String key, String owner) {
        Path file = resolve(key);
        try {
            var info = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!info.isRegularFile()) return Ownership.UNKNOWN;
            var view = Files.getFileAttributeView(file, UserDefinedFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
            if (view == null) return Ownership.UNKNOWN;
            if (!view.list().contains(OWNER_ATTRIBUTE)) return Ownership.OTHER;
            int size = view.size(OWNER_ATTRIBUTE);
            if (size <= 0 || size > 128) return Ownership.UNKNOWN;
            var bytes = ByteBuffer.allocate(size);
            if (view.read(OWNER_ATTRIBUTE, bytes) != size) return Ownership.UNKNOWN;
            bytes.flip();
            return owner.equals(StandardCharsets.US_ASCII.decode(bytes).toString()) ? Ownership.OWNED : Ownership.OTHER;
        } catch (java.nio.file.NoSuchFileException e) {
            return Ownership.ABSENT;
        } catch (UnsupportedOperationException e) {
            return Ownership.UNKNOWN;
        } catch (IOException e) {
            throw new UnavailableException("无法检查附件归属", e);
        }
    }

    @Override
    public Optional<InputStream> openStream(String key) {
        try { return Optional.of(Files.newInputStream(resolve(key))); }
        catch (java.nio.file.NoSuchFileException e) { return Optional.empty(); }
        catch (IOException e) { throw new UnavailableException("对象流读取失败：" + key, e); }
    }

    @Override
    public void cleanupAbandonedUploads() {
        Path staging = root.resolve(TEMP_DIR);
        if (!Files.isDirectory(staging, LinkOption.NOFOLLOW_LINKS)) return;
        FileTime cutoff = FileTime.from(Instant.now().minus(Duration.ofMinutes(30)));
        try (var files = Files.newDirectoryStream(staging, "*.tmp")) {
            int inspected = 0;
            for (Path file : files) {
                String name = file.getFileName().toString();
                try {
                    if (!(name.startsWith("upload-") || name.startsWith("reap-"))
                            || ACTIVE_STAGING.contains(file) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                            || Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).compareTo(cutoff) > 0) continue;
                    if (++inspected > 100) break;
                    recoverStaging(file, staging, cutoff, name.startsWith("upload-"));
                } catch (java.nio.file.NoSuchFileException | OverlappingFileLockException ignored) {
                    // 另一个写入者或回收者正在使用该文件。
                } catch (IOException e) {
                    log.warn("上传暂存回收未完成，将再次尝试", e);
                }
            }
        } catch (IOException e) {
            throw new UnavailableException("无法检查上传暂存", e);
        }
    }

    private static void recoverStaging(Path file, Path staging, FileTime cutoff, boolean original) throws IOException {
        Path tomb = null;
        boolean moved = false;
        try (var channel = FileChannel.open(file, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
             var lock = channel.tryLock()) {
            if (lock == null || ACTIVE_STAGING.contains(file)
                    || Files.getLastModifiedTime(file, LinkOption.NOFOLLOW_LINKS).compareTo(cutoff) > 0) return;
            if (original) {
                // 改名后，即使旧写入者恢复也不能再通过原路径打开该文件。
                tomb = Files.createTempFile(staging, "reap-", ".tmp");
                try {
                    Files.move(file, tomb, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    moved = true;
                } finally {
                    if (!moved) Files.deleteIfExists(tomb);
                }
            }
        }
        if (original && moved) Files.deleteIfExists(tomb);
        else if (!original) Files.deleteIfExists(file);
    }

    @Override
    public boolean exists(String key) {
        try {
            return Files.readAttributes(resolve(key), java.nio.file.attribute.BasicFileAttributes.class).isRegularFile();
        } catch (java.nio.file.NoSuchFileException e) {
            return false;
        } catch (IOException e) {
            throw new UnavailableException("无法核实对象是否存在：" + key, e);
        }
    }

    @Override
    public List<String> list(String prefix) {
        String normalized = prefix == null ? "" : prefix;
        try (Stream<Path> paths = Files.walk(root)) {
            return paths.filter(Files::isRegularFile)
                    .filter(p -> !p.startsWith(root.resolve(TEMP_DIR)))
                    .map(p -> root.relativize(p).toString().replace('\\', '/'))
                    .filter(name -> name.startsWith(normalized))
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException("对象列表读取失败：" + root, e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            Files.deleteIfExists(resolve(key));
        } catch (IOException e) {
            throw new UnavailableException("对象删除失败：" + key, e);
        }
    }

    /** key 越出存储根目录就拒绝：别让一个 {@code ../} 把别处的文件读出来。 */
    private Path resolve(String key) {
        Path target = root.resolve(key).normalize();
        if (!target.startsWith(root) || target.startsWith(root.resolve(TEMP_DIR))) {
            throw new IllegalArgumentException("非法的对象 key（越出存储根目录）：" + key);
        }
        return target;
    }
}
