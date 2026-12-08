package com.djzy.assistant.knowledge;

import java.io.IOException;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.OpenOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Directories are resolved on the knowledge service host, never on the browser host. */
@Service
public class KnowledgeDirectory {
    private final KnowledgeDirectoryMapper sources;
    public KnowledgeDirectory(KnowledgeDirectoryMapper sources) { this.sources=sources; }
    public record Entry(String relativePath,long sizeBytes,long modifiedMillis,boolean supported) {}
    public record Opened(SeekableByteChannel channel,long sizeBytes,long modifiedMillis) implements AutoCloseable {
        @Override public void close() throws IOException { channel.close(); }
    }

    private Path root(String library,UUID sourceId,long revision) throws IOException {
        if(library==null || sourceId==null || revision<1) throw new IllegalArgumentException("缺少资料来源版本");
        String configured=sources.root(library,sourceId,revision);
        if(configured==null) throw new IllegalArgumentException("资料来源不存在、已停用或配置已改变，请重新扫描");
        Path path=Path.of(configured);
        if(!path.isAbsolute()) throw new IllegalArgumentException("服务端目录必须是绝对路径");
        Path root=path.toRealPath();
        if(!Files.isDirectory(root)) throw new IllegalArgumentException("服务端目录不可用");
        return root;
    }

    public List<Entry> scan(String library,UUID sourceId,long revision) throws IOException {
        Path root=root(library,sourceId,revision);
        try(var paths=Files.walk(root)) {
            return paths.filter(path -> Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)).map(path -> {
                try {
                    String relative=root.relativize(path).toString().replace('\\','/');
                    String lower=relative.toLowerCase(Locale.ROOT);
                    var attributes=Files.readAttributes(path,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                    return new Entry(relative,attributes.size(),attributes.lastModifiedTime().toMillis(),
                            lower.endsWith(".xmind") || lower.endsWith(".pdf") || lower.endsWith(".md") || lower.endsWith(".markdown"));
                } catch(IOException e) { throw new java.io.UncheckedIOException(e); }
            }).sorted(Comparator.comparing(Entry::relativePath)).toList();
        }
    }

    public Opened open(String library,UUID sourceId,long revision,String relative) throws IOException {
        if(relative==null || relative.isBlank()) throw new IllegalArgumentException("缺少文件路径");
        Path root=root(library,sourceId,revision);
        Path child=Path.of(relative.replace('/',java.io.File.separatorChar));
        if(child.isAbsolute()) throw new IllegalArgumentException("文件路径无效");
        Path candidate=root.resolve(child).normalize();
        if(!candidate.startsWith(root) || candidate.equals(root) || Files.isSymbolicLink(candidate)) throw new IllegalArgumentException("文件路径无效");
        Path real=candidate.toRealPath();
        if(!real.startsWith(root) || !Files.isRegularFile(real,LinkOption.NOFOLLOW_LINKS)) throw new IllegalArgumentException("文件不可访问");
        SeekableByteChannel channel=Files.newByteChannel(real,Set.<OpenOption>of(StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS));
        try { return new Opened(channel,channel.size(),Files.getLastModifiedTime(real,LinkOption.NOFOLLOW_LINKS).toMillis()); }
        catch(Exception e) { channel.close(); throw e; }
    }
}
