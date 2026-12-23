package com.djzy.assistant.common.api;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.http.HttpTimeoutException;
import java.time.Duration;

/** 同步转发授权原文。显式结束帧防止网关提交 HTTP 200 后断流被误当作完整 JSON。 */
public final class AnalysisTransfer {
    private static final int CHUNK = 64 * 1024;

    private AnalysisTransfer() {}

    public static void forward(InputStream body, OutputStream target, Duration timeout) throws IOException {
        var out = new DataOutputStream(target);
        var timer = expire(body, timeout);
        try {
            byte[] buffer = new byte[CHUNK];
            for (int n; (n = body.read(buffer)) != -1;) {
                if (n == 0) continue;
                out.writeInt(n);
                out.write(buffer, 0, n);
            }
            out.writeInt(0);
            out.flush();
        } finally {
            timer.interrupt();
        }
    }

    /** 读取一帧时把原字节写入新文件，调用方同时顺序解析元信息，避免再读一遍磁盘。 */
    public static InputStream receive(InputStream body, OutputStream file, Duration timeout) throws IOException {
        var in = new DataInputStream(body);
        var timer = expire(body, timeout);
        return new InputStream() {
            private final byte[] buffer = new byte[CHUNK];
            private int offset;
            private int length;

            private boolean availableFrame() throws IOException {
                if (length < 0) return false;
                if (offset < length) return true;
                int size = in.readInt();
                if (size == 0) {
                    if (in.read() != -1) throw new IOException("分片传输未正常结束");
                    length = -1;
                    return false;
                }
                if (size < 0 || size > CHUNK) throw new IOException("分片传输长度无效");
                in.readFully(buffer, 0, size);
                file.write(buffer, 0, size);
                offset = 0;
                length = size;
                return true;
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
    private static Thread expire(InputStream body, Duration timeout) throws HttpTimeoutException {
        if (timeout.isNegative() || timeout.isZero()) throw new HttpTimeoutException("分片传输时间不足");
        return Thread.startVirtualThread(() -> {
            try {
                Thread.sleep(timeout);
                body.close();
            } catch (InterruptedException | IOException ignored) {}
        });
    }
}
