package com.djzy.assistant.common.storage;

import java.util.List;
import java.util.Optional;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 对象存储端口（§19.2 M3 技能包，后续多实例共享文件也走它）：按 key 存/取一段字节。
 *
 * <p>**为什么要有这个端口**：本机开发用文件系统就够了，上了生产（多实例）必须换成对象存储，
 * 否则每个实例只看得见自己的磁盘。换的时候应该只动「装配」，不动业务代码——所以业务只认这个接口。
 *
 * <p>**为什么桶名 / 前缀不在 key 里**：那是「存储实例的属性」（同一套代码连不同环境，数据不能串在一起），
 * 由实现的配置决定；调用方只管业务意义上的 key。
 *
 * <p>**为什么写是「不覆盖」**：技能包按内容哈希命名，同一个 key 必然是同一份内容（§19.2）。
 * 不覆盖既省一次写，也顺带把「同名不同内容」这种不该发生的事挡在门外。
 */
public interface ObjectStorage {
    enum Ownership { OWNED, OTHER, ABSENT, UNKNOWN }

    /** @return true = 这次真的写进去了；false = 键已存在，什么都没动 */
    boolean putIfAbsent(String key, byte[] content);

    /** 读；对象不存在返回空（「没有」是正常情况，不是异常）。 */
    Optional<byte[]> get(String key);

    /**
     * 流式条件写入，键已存在则不能覆盖；输入流由调用方关闭，长度须由调用方准确提供。
     * 对象权限、生命周期和后续读取由业务处理。
     */
    default boolean putStreamIfAbsent(String key, InputStream content, long length) {
        throw new UnsupportedOperationException("该存储不支持流式不可覆盖写入");
    }

    /** 条件上传平台本地文件；实现可按需重读文件片段，不得覆盖已有对象。 */
    default boolean putFileIfAbsent(String key, Path file, long length) {
        try {
            if (Files.size(file) != length) throw new java.io.IOException("文件大小已变化");
            try (var in = Files.newInputStream(file)) {
                return putStreamIfAbsent(key, in, length);
            }
        } catch (java.io.IOException e) {
            throw new UnavailableException("文件读取失败", e);
        }
    }

    /** 条件写入时附加平台持有的归属标记；默认实现不支持标记，回收时必须保守处理。 */
    default boolean putOwnedStreamIfAbsent(String key, InputStream content, long length, String owner) {
        return putStreamIfAbsent(key, content, length);
    }

    default boolean putOwnedFileIfAbsent(String key, Path file, long length, String owner) {
        try {
            if (Files.size(file) != length) throw new java.io.IOException("文件大小已变化");
            try (var in = Files.newInputStream(file)) {
                return putOwnedStreamIfAbsent(key, in, length, owner);
            }
        } catch (java.io.IOException e) {
            throw new UnavailableException("文件读取失败", e);
        }
    }

    /** 若使用分片上传，实现须在写入分片前回传本次上传编号。 */
    default boolean putOwnedFileIfAbsent(String key, Path file, long length, String owner,
                                        java.util.function.Consumer<String> onMultipartCreated) {
        return putOwnedFileIfAbsent(key, file, length, owner);
    }

    /** 不能可靠识别时返回 UNKNOWN，调用方不得据此删除。 */
    default Ownership ownership(String key, String owner) { return Ownership.UNKNOWN; }

    /** 批次已被平台隔离后，仅中止已记录编号的上传。 */
    default void abortUnfinishedUpload(String key, String uploadId) {}

    /** 流式读取；调用方负责关闭返回的流。 */
    default Optional<InputStream> openStream(String key) {
        throw new UnsupportedOperationException("该存储不支持流式读取");
    }

    /** 尽力回收已确认不再写入的本地上传暂存；远端分片生命周期由存储实现管理。 */
    default void cleanupAbandonedUploads() {}

    boolean exists(String key);

    /** 列出前缀下的所有 key（字典序）；前缀传空串即列全部。 */
    List<String> list(String prefix);

    /** 删除；对象本来就不存在也算成功（幂等，调用方不必先查后删）。 */
    void delete(String key);

    /**
     * 短期下载链接（§18.4.5 W2「返回短期有效的下载链接」）。
     *
     * <p>默认**不支持**：本机文件系统实现没有「签名 URL」这个概念（对象就在本机目录里，
     * 给它编一个 HTTP 链接反而是假信息）。只有能签名的实现（S3 兼容）覆写它；
     * 调用方拿到空值时应如实说明「本次没有可直接下载的链接」，而不是回一个本地路径。
     *
     * @param key 业务 key
     * @param ttl 链接有效期；null / 非正数由实现取默认值
     * @return 可直接 GET 的临时链接；不支持时为空
     */
    default Optional<String> presignedGetUrl(String key, java.time.Duration ttl) {
        return Optional.empty();
    }

    /** 存储不可用 / 读写失败：调用方按「服务暂不可用」处理，不许吞掉。 */
    final class UnavailableException extends RuntimeException {

        public UnavailableException(String message, Throwable cause) {
            super(message, cause);
        }

        public UnavailableException(String message) {
            super(message);
        }
    }
}
