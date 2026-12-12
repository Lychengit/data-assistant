package com.djzy.assistant.common.storage;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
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

    public LocalFileObjectStorage(Path root) {
        this.root = root.toAbsolutePath().normalize();
        try {
            Files.createDirectories(this.root);
        } catch (IOException e) {
            throw new UnavailableException("对象存储目录不可用：" + this.root, e);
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
        if (content == null || length < 0) throw new IllegalArgumentException("对象流及长度无效");
        Path target = resolve(key);
        Path temp = null;
        try {
            Files.createDirectories(target.getParent());
            Path staging = root.resolve(TEMP_DIR);
            Files.createDirectories(staging);
            temp = Files.createTempFile(staging, "upload-", ".tmp");
            try (var out = Files.newOutputStream(temp)) {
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
            }
            // 原子建立目标硬链接；不能用 ATOMIC_MOVE，因为某些系统会覆盖已存在的目标。
            try { Files.createLink(target, temp); }
            catch (FileAlreadyExistsException e) { return false; }
            return true;
        } catch (IOException | UnsupportedOperationException e) {
            throw new UnavailableException("对象流写入失败：" + key, e);
        } finally {
            if (temp != null) {
                try { Files.deleteIfExists(temp); }
                catch (IOException e) { log.warn("临时上传文件清理失败，需清理暂存目录", e); }
            }
        }
    }

    @Override
    public Optional<InputStream> openStream(String key) {
        try { return Optional.of(Files.newInputStream(resolve(key))); }
        catch (java.nio.file.NoSuchFileException e) { return Optional.empty(); }
        catch (IOException e) { throw new UnavailableException("对象流读取失败：" + key, e); }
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
