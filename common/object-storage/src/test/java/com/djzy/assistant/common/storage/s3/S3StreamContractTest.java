package com.djzy.assistant.common.storage.s3;

import static org.junit.jupiter.api.Assertions.*;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

class S3StreamContractTest {
    @Test void 条件写入携带不可覆盖请求且冲突不会伪装成功() {
        AtomicInteger status = new AtomicInteger(200);
        S3Client client = (S3Client) Proxy.newProxyInstance(S3Client.class.getClassLoader(), new Class<?>[] {S3Client.class},
                (proxy, method, args) -> {
                    if (!method.getName().equals("putObject")) throw new UnsupportedOperationException(method.getName());
                    PutObjectRequest req = (PutObjectRequest) args[0];
                    assertEquals("*", req.ifNoneMatch());
                    assertEquals(3L, req.contentLength());
                    assertInstanceOf(RequestBody.class, args[1]);
                    if (status.get() != 200) throw S3Exception.builder().statusCode(status.get()).build();
                    return PutObjectResponse.builder().build();
                });
        ObjectStorage storage = new S3ObjectStorage(client, "bucket", "prefix");
        byte[] bytes = "abc".getBytes(StandardCharsets.UTF_8);
        assertTrue(storage.putStreamIfAbsent("key", new ByteArrayInputStream(bytes), 3));
        status.set(412);
        assertFalse(storage.putStreamIfAbsent("key", new ByteArrayInputStream(bytes), 3));
        assertFalse(storage.putIfAbsent("key", bytes));
        status.set(409);
        assertThrows(ObjectStorage.UnavailableException.class,
                () -> storage.putStreamIfAbsent("key", new ByteArrayInputStream(bytes), 3));
    }
}
