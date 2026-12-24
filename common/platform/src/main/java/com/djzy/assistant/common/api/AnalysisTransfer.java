package com.djzy.assistant.common.api;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

/** 同步转发授权原文。显式结束帧防止网关提交 HTTP 200 后断流被误当作完整 JSON。 */
public final class AnalysisTransfer {
    private static final int CHUNK = 64 * 1024;

    private AnalysisTransfer() {}

    /** 上游暂时不可达或分片尚未收完，可按原游标重新获取。协议错误和本地写盘失败不在此列。 */
    public static final class Retryable extends IOException {
        public Retryable(IOException cause) {
            super(cause);
        }
    }

    public static void forward(InputStream body, OutputStream target, Duration timeout) throws IOException {
        var out = new DataOutputStream(target);
        var expired = new AtomicBoolean();
        var timer = expire(body, timeout, expired);
        try {
            byte[] buffer = new byte[CHUNK];
            for (int n; (n = body.read(buffer)) != -1;) {
                if (n == 0) continue;
                out.writeInt(n);
                out.write(buffer, 0, n);
            }
            if (expired.get()) throw new HttpTimeoutException("分片传输超时");
            out.writeInt(0);
            out.flush();
        } finally {
            timer.interrupt();
        }
    }

    /** 读取一帧时把原字节写入新文件，调用方同时顺序解析元信息，避免再读一遍磁盘。 */
    public static InputStream receive(InputStream body, OutputStream file, Duration timeout) throws IOException {
        var in = new DataInputStream(body);
        var expired = new AtomicBoolean();
        var timer = expire(body, timeout, expired);
        return new InputStream() {
            private final byte[] buffer = new byte[CHUNK];
            private int offset;
            private int length;

            private boolean availableFrame() throws IOException {
                if (length < 0) return false;
                if (offset < length) return true;
                int size;
                try {
                    size = in.readInt();
                } catch (IOException e) {
                    throw transportFailure(e);
                }
                if (size == 0) {
                    int remaining;
                    try {
                        remaining = in.read();
                    } catch (IOException e) {
                        throw transportFailure(e);
                    }
                    if (expired.get()) throw transportFailure(new HttpTimeoutException("分片传输超时"));
                    if (remaining != -1) throw new IOException("分片传输未正常结束");
                    length = -1;
                    return false;
                }
                if (size < 0 || size > CHUNK) throw new IOException("分片传输长度无效");
                try {
                    in.readFully(buffer, 0, size);
                } catch (IOException e) {
                    throw transportFailure(e);
                }
                file.write(buffer, 0, size);
                offset = 0;
                length = size;
                return true;
            }

            private Retryable transportFailure(IOException cause) {
                return new Retryable(expired.get() ? new HttpTimeoutException("分片传输超时") : cause);
            }

            @Override public int read() throws IOException {
                return availableFrame() ? buffer[offset++] & 255 : -1;
            }

            @Override public int read(byte[] bytes, int off, int len) throws IOException {
                if (len == 0) return 0;
                if (!availableFrame()) return -1;
                int n = Math.min(length - offset, len);
                System.arraycopy(buffer, offset, bytes, off, n);
                offset += n;
                return n;
            }

            @Override public void close() throws IOException {
                timer.interrupt();
                in.close();
            }
        };
    }

    // JDK 21 的 ofInputStream 在收到响应头后返回，读取正文另受绝对预算约束。
    private static Thread expire(InputStream body, Duration timeout, AtomicBoolean expired)
            throws HttpTimeoutException {
        if (timeout.isNegative() || timeout.isZero()) throw new HttpTimeoutException("分片传输时间不足");
        return Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(timeout);
                expired.set(true);
                body.close();
            } catch (InterruptedException | IOException ignored) {}
        });
    }
}
