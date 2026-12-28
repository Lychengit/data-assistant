package com.djzy.assistant.common.storage.s3;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.net.URI;
import java.io.InputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.AbortMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompleteMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.CompletedMultipartUpload;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.CreateMultipartUploadRequest;
import software.amazon.awssdk.services.s3.model.UploadPartRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.model.S3Object;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

/**
 * S3 兼容实现（MinIO / 阿里云 OSS / 腾讯云 COS 都是这一套协议）。
 *
 * <p>这个类的存在理由就是「多副本」：Agent 多实例部署时，每个实例都要看见同一份文件，
 * 而本地磁盘做不到——所以把文件放进共享的对象存储里。
 *
 * <p>几个刻意的选择：
 * <ul>
 *   <li><b>不自动建桶</b>：桶是运维资产（谁建、放哪、什么生命周期策略），由部署时建好；
 *       应用发现桶不存在会明确报错，而不是偷偷建一个可能放错地方的桶。</li>
 *   <li><b>putIfAbsent 条件写入</b>：服务端原子拒绝覆盖已存在对象。</li>
 *   <li><b>列表分页到底</b>：S3 单次最多返回 1000 个，这里用分页器一次取全。</li>
 * </ul>
 */
public final class S3ObjectStorage implements ObjectStorage, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(S3ObjectStorage.class);
    private static final String OWNER_METADATA = "da-report-owner";

    private final S3Client client;
    private final String bucket;
    private final String keyPrefix;
    private final boolean ownsClient;
    private final boolean pathStyle;
    /**
     * 预签名器（只有需要「短期下载链接」时才建）。
     *
     * <p>懒建而不是构造时必建：绝大多数调用（技能包读写、工作区）根本用不到签名，为一个用不上的
     * 能力多开一套连接池不划算。用 volatile + 双检锁保证只建一次。
     */
    private volatile S3Presigner presigner;

    public S3ObjectStorage(S3Client client, String bucket, String keyPrefix) {
        this(client, bucket, keyPrefix, false, true);
    }

    S3ObjectStorage(S3Client client, String bucket, String keyPrefix, boolean ownsClient) {
        this(client, bucket, keyPrefix, ownsClient, true);
    }

    /**
     * @param pathStyle 与建 client 时用的是不是同一个值。预签名链接必须与主客户端同一套寻址方式：
     *     自建存储（MinIO）只认 path-style，签成 virtual-hosted 会得到一个解析不了的主机名
     */
    S3ObjectStorage(S3Client client, String bucket, String keyPrefix, boolean ownsClient, boolean pathStyle) {
        this.client = client;
        this.bucket = bucket;
        this.keyPrefix = normalizePrefix(keyPrefix);
        this.ownsClient = ownsClient;
        this.pathStyle = pathStyle;
    }

    /** 按配置建一个实现；配置不完整就在这里拒绝启动（别等到第一次上传才发现）。 */
    public static S3ObjectStorage from(ObjectStorageProperties properties) {
        ObjectStorageProperties.S3 s3 = properties.getS3();
        require(s3.getEndpoint(), "object-storage.s3.endpoint");
        require(s3.getBucket(), "object-storage.s3.bucket");
        require(s3.getAccessKey(), "object-storage.s3.access-key");
        require(s3.getSecretKey(), "object-storage.s3.secret-key");
        S3Client client = S3Client.builder()
                .endpointOverride(URI.create(s3.getEndpoint()))
                .region(Region.of(s3.getRegion()))
                .credentialsProvider(StaticCredentialsProvider.create(
                        AwsBasicCredentials.create(s3.getAccessKey(), s3.getSecretKey())))
                .forcePathStyle(s3.isPathStyle())
                .build();
        log.info("对象存储使用 S3 兼容实现：endpoint={} bucket={} keyPrefix={}",
                s3.getEndpoint(), s3.getBucket(), properties.getKeyPrefix());
        return new S3ObjectStorage(client, s3.getBucket(), properties.getKeyPrefix(), true, s3.isPathStyle());
    }

    @Override
    public boolean putIfAbsent(String key, byte[] content) {
        if (content == null) throw new IllegalArgumentException("对象内容不能为空");
        return putStreamIfAbsent(key, new java.io.ByteArrayInputStream(content), content.length);
    }

    @Override
    public Optional<byte[]> get(String key) {
        GetObjectRequest request = GetObjectRequest.builder().bucket(bucket).key(fullKey(key)).build();
        try (var response = client.getObject(request)) {
            return Optional.of(response.readAllBytes());
        } catch (S3Exception e) {
            if (isNotFound(e)) {
                return Optional.empty();
            }
            throw new UnavailableException("对象读取失败：" + key, e);
        } catch (java.io.IOException e) {
            throw new UnavailableException("对象读取失败：" + key, e);
        }
    }

    @Override
    public boolean putStreamIfAbsent(String key, InputStream content, long length) {
        return putStream(key, content, length, null);
    }

    @Override
    public boolean putOwnedStreamIfAbsent(String key, InputStream content, long length, String owner) {
        requireOwner(owner);
        return putStream(key, content, length, owner);
    }

    private boolean putStream(String key, InputStream content, long length, String owner) {
        if (content == null || length < 0) {
            throw new IllegalArgumentException("对象流及长度无效");
        }
        var builder = PutObjectRequest.builder().bucket(bucket).key(fullKey(key))
                .contentLength(length).ifNoneMatch("*");
        if (owner != null) builder.metadata(java.util.Map.of(OWNER_METADATA, owner));
        var request = builder.build();
        try {
            client.putObject(request, RequestBody.fromInputStream(content, length));
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 412) return false;
            throw new UnavailableException("对象流写入失败：" + key, e);
        }
    }

    @Override
    public boolean putFileIfAbsent(String key, Path file, long length) {
        return putFile(key, file, length, null, null);
    }

    @Override
    public boolean putOwnedFileIfAbsent(String key, Path file, long length, String owner) {
        requireOwner(owner);
        return putFile(key, file, length, owner, null);
    }

    @Override
    public boolean putOwnedFileIfAbsent(String key, Path file, long length, String owner, Consumer<String> onMultipartCreated) {
        requireOwner(owner);
        if (onMultipartCreated == null) throw new IllegalArgumentException("分片回调缺失");
        return putFile(key, file, length, owner, onMultipartCreated);
    }

    private boolean putFile(String key, Path file, long length, String owner, Consumer<String> onMultipartCreated) {
        if (length < 0 || length > 5L * 1024 * 1024 * 1024 * 1024)
            throw new IllegalArgumentException("文件超出对象存储范围");
        try {
            if (Files.size(file) != length) throw new IOException("文件大小已变化");
        } catch (IOException e) {
            throw new UnavailableException("文件读取失败", e);
        }
        if (length <= 64L * 1024 * 1024)
            return owner == null ? ObjectStorage.super.putFileIfAbsent(key, file, length)
                    : ObjectStorage.super.putOwnedFileIfAbsent(key, file, length, owner);
        String target = fullKey(key);
        String upload = null;
        boolean completed = false;
        try {
            var create = CreateMultipartUploadRequest.builder().bucket(bucket).key(target);
            if (owner != null) create.metadata(java.util.Map.of(OWNER_METADATA, owner));
            upload = client.createMultipartUpload(create.build()).uploadId();
            if (upload == null || upload.isBlank()) throw new UnavailableException("分片上传未取得标识");
            if (onMultipartCreated != null) onMultipartCreated.accept(upload);
            long partSize = Math.max(16L * 1024 * 1024, length / 10000 + (length % 10000 == 0 ? 0 : 1));
            var parts = new ArrayList<CompletedPart>();
            for (long offset = 0; offset < length;) {
                long start = offset;
                long size = Math.min(partSize, length - offset);
                int number = parts.size() + 1;
                var request = UploadPartRequest.builder().bucket(bucket).key(target).uploadId(upload)
                        .partNumber(number).contentLength(size).build();
                var body = RequestBody.fromContentProvider(() -> filePart(file, start, size),
                        size, "application/octet-stream");
                String etag = client.uploadPart(request, body).eTag();
                if (etag == null || etag.isBlank()) throw new UnavailableException("分片上传缺少校验标识");
                parts.add(CompletedPart.builder().partNumber(number).eTag(etag).build());
                offset += size;
            }
            if (Files.size(file) != length) throw new IOException("文件大小已变化");
            client.completeMultipartUpload(CompleteMultipartUploadRequest.builder().bucket(bucket).key(target)
                    .uploadId(upload).ifNoneMatch("*")
                    .multipartUpload(CompletedMultipartUpload.builder().parts(parts).build()).build());
            completed = true;
            return true;
        } catch (S3Exception e) {
            if (e.statusCode() == 412) return false;
            throw new UnavailableException("对象分片写入失败", e);
        } catch (IOException | UncheckedIOException e) {
            throw new UnavailableException("文件分片读取失败", e);
        } finally {
            if (upload != null && !completed) {
                try {
                    client.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(bucket).key(target)
                            .uploadId(upload).build());
                } catch (RuntimeException e) {
                    log.warn("未完成的对象分片清理失败，需要存储生命周期规则回收", e);
                }
            }
        }
    }

    private static void requireOwner(String owner) {
        if (owner == null || !owner.matches("[0-9a-f-]{36}")) throw new IllegalArgumentException("归属标记无效");
    }

    @Override
    public Ownership ownership(String key, String owner) {
        requireOwner(owner);
        try {
            var result = client.headObject(HeadObjectRequest.builder().bucket(bucket).key(fullKey(key)).build());
            return owner.equals(result.metadata().get(OWNER_METADATA)) ? Ownership.OWNED : Ownership.OTHER;
        } catch (S3Exception e) {
            if (isNotFound(e)) return Ownership.ABSENT;
            throw new UnavailableException("无法检查附件归属", e);
        }
    }

    @Override
    public void abortUnfinishedUpload(String key, String uploadId) {
        if (uploadId == null || uploadId.isBlank()) throw new IllegalArgumentException("分片上传编号无效");
        String target = fullKey(key);
        try {
            client.abortMultipartUpload(AbortMultipartUploadRequest.builder().bucket(bucket).key(target)
                    .uploadId(uploadId).build());
        } catch (S3Exception e) {
            if (!isNotFound(e)) throw new UnavailableException("无法回收未完成的附件分片", e);
        }
    }

    private static InputStream filePart(Path file, long offset, long size) {
        try {
            FileChannel channel = FileChannel.open(file, StandardOpenOption.READ);
            try {
                channel.position(offset);
                return new FilterInputStream(Channels.newInputStream(channel)) {
                    private long remaining = size;
                    @Override public int read() throws IOException {
                        if (remaining == 0) return -1;
                        int value = super.read();
                        if (value < 0) throw new IOException("文件分片不完整");
                        remaining--;
                        return value;
                    }
                    @Override public int read(byte[] bytes, int start, int len) throws IOException {
                        if (len == 0) return 0;
                        if (remaining == 0) return -1;
                        int count = super.read(bytes, start, (int) Math.min(len, remaining));
                        if (count < 0) throw new IOException("文件分片不完整");
                        remaining -= count;
                        return count;
                    }
                };
            } catch (IOException e) {
                channel.close();
                throw e;
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Override
    public Optional<InputStream> openStream(String key) {
        var request = GetObjectRequest.builder().bucket(bucket).key(fullKey(key)).build();
        try { return Optional.of(client.getObject(request)); }
        catch (S3Exception e) {
            if (isNotFound(e)) return Optional.empty();
            throw new UnavailableException("对象流读取失败：" + key, e);
        }
    }

    @Override
    public boolean exists(String key) {
        HeadObjectRequest request = HeadObjectRequest.builder().bucket(bucket).key(fullKey(key)).build();
        try {
            client.headObject(request);
            return true;
        } catch (S3Exception e) {
            if (isNotFound(e)) {
                return false;
            }
            throw new UnavailableException("对象查询失败：" + key, e);
        }
    }

    @Override
    public List<String> list(String prefix) {
        String fullPrefix = fullKey(prefix == null ? "" : prefix);
        ListObjectsV2Request request = ListObjectsV2Request.builder()
                .bucket(bucket)
                .prefix(fullPrefix)
                .build();
        List<String> keys = new ArrayList<>();
        try {
            for (var page : client.listObjectsV2Paginator(request)) {
                for (S3Object object : page.contents()) {
                    keys.add(stripPrefix(object.key()));
                }
            }
        } catch (S3Exception e) {
            throw new UnavailableException("对象列表读取失败：prefix=" + prefix, e);
        }
        return List.copyOf(keys);
    }

    @Override
    public void delete(String key) {
        DeleteObjectRequest request =
                DeleteObjectRequest.builder().bucket(bucket).key(fullKey(key)).build();
        try {
            client.deleteObject(request);
        } catch (S3Exception e) {
            throw new UnavailableException("对象删除失败：" + key, e);
        }
    }

    /**
     * 预签名 GET 链接（§18.4.5 W2）：**短期**、只对这个 key、拿到链接的人不需要凭据就能下载。
     *
     * <p>为什么不自己拼一个 http://host/bucket/key：桶默认是私有的，那样拼出来的链接要么 403、
     * 要么要求把桶设成匿名可读——后者等于把导出文件对全网开放。而「链接只对拿到它的人有效、
     * 到点自动失效」正是导出这类数据的正确形态。
     *
     * <p>签名器从**同一个 client 的配置**派生（endpoint / region / 凭据 / path-style），
     * 所以不存在「主客户端与签名器配成两套」的漂移；MinIO 这类自建存储必须保持 path-style，
     * 否则签出来的链接指向 bucket.host 这种解析不了的主机名。
     */
    @Override
    public Optional<String> presignedGetUrl(String key, java.time.Duration ttl) {
        java.time.Duration effective =
                (ttl == null || ttl.isZero() || ttl.isNegative()) ? java.time.Duration.ofMinutes(15) : ttl;
        GetObjectPresignRequest request = GetObjectPresignRequest.builder()
                .signatureDuration(effective)
                .getObjectRequest(builder -> builder.bucket(bucket).key(fullKey(key)))
                .build();
        try {
            return Optional.of(getPresigner().presignGetObject(request).url().toString());
        } catch (S3Exception e) {
            throw new UnavailableException("对象签名失败：" + key, e);
        }
    }

    private S3Presigner getPresigner() {
        S3Presigner local = presigner;
        if (local != null) {
            return local;
        }
        synchronized (this) {
            if (presigner == null) {
                presigner = presignerOf(client);
            }
            return presigner;
        }
    }

    private S3Presigner presignerOf(S3Client client) {
        var configuration = client.serviceClientConfiguration();
        S3Presigner.Builder builder = S3Presigner.builder()
                .region(configuration.region())
                .credentialsProvider(configuration.credentialsProvider());
        configuration.endpointOverride().ifPresent(builder::endpointOverride);
        builder.serviceConfiguration(software.amazon.awssdk.services.s3.S3Configuration.builder()
                .pathStyleAccessEnabled(pathStyle)
                .build());
        return builder.build();
    }

    /** 关闭 SDK 客户端（不关会留下 HTTP 连接池和后台线程）。只关自己建的那个。 */
    @Override
    public void close() {
        S3Presigner local = presigner;
        if (local != null) {
            local.close();
        }
        if (ownsClient) {
            client.close();
        }
    }

    /** S3 对「不存在」的两种表达：404（HeadObject）与 NoSuchKey（GetObject）。 */
    private static boolean isNotFound(S3Exception e) {
        return e.statusCode() == 404 || e instanceof software.amazon.awssdk.services.s3.model.NoSuchKeyException;
    }

    private String fullKey(String key) {
        return keyPrefix + key;
    }

    private String stripPrefix(String fullKey) {
        return fullKey.startsWith(keyPrefix) ? fullKey.substring(keyPrefix.length()) : fullKey;
    }

    private static String normalizePrefix(String prefix) {
        if (prefix == null || prefix.isBlank()) {
            return "";
        }
        String trimmed = prefix.trim();
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        return trimmed.endsWith("/") ? trimmed : trimmed + "/";
    }

    private static void require(String value, String propertyName) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("object-storage.provider=s3 时必填：" + propertyName);
        }
    }
}
