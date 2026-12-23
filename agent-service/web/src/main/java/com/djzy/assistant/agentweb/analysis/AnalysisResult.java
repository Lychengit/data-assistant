package com.djzy.assistant.agentweb.analysis;

import static com.djzy.assistant.agentweb.analysis.AnalysisData.JSON;

import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeoutException;

/** 分段按 UTF-8 字节定位，不向模型暴露宿主路径，也不把片段当成独立的 JSON。 */
record AnalysisResult(Path path, long bytes, String type, long items) {
    static final int INLINE = 16 * 1024;

    static AnalysisResult inspect(Path path, long end, Runnable owner) throws IOException, TimeoutException {
        long size = Files.size(path);
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8);
             var parser = JSON.getFactory().createParser(reader)) {
            var first = parser.nextToken();
            if (first == null) return null;
            String type = switch (first) {
                case START_ARRAY -> "array";
                case START_OBJECT -> "object";
                default -> "scalar";
            };
            long count = 0;
            if (first.isStructStart()) {
                int depth = 1;
                long tokens = 0;
                while (depth > 0) {
                    JsonToken t = parser.nextToken();
                    if (t == null) return null;
                    if (depth == 1 && (t.isScalarValue() || t.isStructStart())) count++;
                    if (t.isStructStart()) depth++;
                    if (t.isStructEnd()) depth--;
                    if (++tokens % 262144 == 0) {
                        if (System.currentTimeMillis() >= end) throw new TimeoutException();
                        owner.run();
                    }
                }
            } else count = 1;
            if (parser.nextToken() != null) return null;
            return new AnalysisResult(path, size, type, count);
        } catch (com.fasterxml.jackson.core.JsonProcessingException | java.nio.charset.CharacterCodingException invalid) {
            return null;
        }
    }

    void describe(ObjectNode result, String id) throws IOException {
        result.put("resultId", id).put("type", type).put("items", items).put("bytes", bytes);
        if (bytes <= INLINE) result.set("summary", JSON.readTree(path.toFile()));
        else result.put("read", "用 analysisId、resultId 和 offset=0 开始分段读取，或提交 code 继续计算");
    }

    void read(ObjectNode result, long offset, int limit) throws IOException {
        if (offset < 0 || offset >= bytes || limit < 4 || limit > INLINE) throw new IllegalArgumentException();
        try (var file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(offset);
            byte[] buffer = new byte[(int) Math.min(bytes - offset, limit + 1)];
            file.readFully(buffer);
            int length = Math.min(limit, buffer.length);
            while (length < buffer.length && length > 0 && (buffer[length] & 0xc0) == 0x80) length--;
            if (length == 0 || (buffer[0] & 0xc0) == 0x80) throw new IllegalArgumentException();
            result.put("offset", offset).put("fragment", StandardCharsets.UTF_8.newDecoder()
                    .decode(ByteBuffer.wrap(buffer, 0, length)).toString()).put("bytes", bytes);
            if (offset + length < bytes) result.put("nextOffset", offset + length);
            else result.put("complete", true);
        }
    }
}
