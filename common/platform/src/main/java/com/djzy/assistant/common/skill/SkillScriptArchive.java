package com.djzy.assistant.common.skill;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** 验证技能附件；只返回受限的相对路径和文件内容，不在服务端解压到文件系统。 */
public final class SkillScriptArchive {
    public static final int MAX_UPLOAD = 5 * 1024 * 1024;
    private static final int MAX_EXPANDED = 20 * 1024 * 1024;
    private static final int MAX_FILES = 200;
    private static final Map<String, String> SCRIPT_INTERPRETERS = Map.of(
            ".py", "python3",
            ".sh", "sh",
            ".js", "node");

    public record Contents(Map<String, byte[]> files) {}

    public static Optional<String> interpreterFor(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0) return Optional.empty();
        String extension = filename.substring(dot).toLowerCase(Locale.ROOT);
        return Optional.ofNullable(SCRIPT_INTERPRETERS.get(extension));
    }

    public static boolean supportsAttachment(String filename) {
        return isZip(filename) || interpreterFor(filename).isPresent();
    }

    private static boolean isZip(String filename) {
        return filename.toLowerCase(Locale.ROOT).endsWith(".zip");
    }

    public Contents inspect(String filename, byte[] data) {
        if (filename == null || data == null || data.length == 0 || data.length > MAX_UPLOAD)
            throw new IllegalArgumentException("附件为空或超过大小限制");
        Map<String, byte[]> files;
        if (interpreterFor(filename).isPresent()) {
            String safeName = path(filename);
            if (safeName.contains("/")) throw new IllegalArgumentException("文件名不能包含目录");
            files = Map.of(safeName, data.clone());
        } else if (isZip(filename)) {
            files = readZip(data);
        } else {
            throw new IllegalArgumentException("仅支持 PY、SH、JS 或 ZIP 文件");
        }
        if (files.keySet().stream().noneMatch(p -> interpreterFor(p).isPresent()))
            throw new IllegalArgumentException("附件中没有受支持的脚本");
        return new Contents(Map.copyOf(files));
    }

    private static Map<String, byte[]> readZip(byte[] data) {
        Map<String, byte[]> files = new LinkedHashMap<>();
        int total = 0;
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data), StandardCharsets.UTF_8)) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                String entryName = entry.getName();
                if (entry.isDirectory()) {
                    path(entryName.endsWith("/") ? entryName.substring(0, entryName.length() - 1) : entryName);
                    continue;
                }
                String normalized = path(entryName);
                if (files.size() >= MAX_FILES || files.containsKey(normalized))
                    throw new IllegalArgumentException("附件文件过多或路径重复");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                int count;
                while ((count = zip.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_EXPANDED) throw new IllegalArgumentException("附件解压后超过大小限制");
                    out.write(buffer, 0, count);
                }
                files.put(normalized, out.toByteArray());
            }
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalArgumentException("ZIP 附件无效或超出限制", e);
        }
        return files;
    }

    private static String path(String value) {
        if (value == null || value.isBlank() || value.length() > 512 || value.startsWith("/")
                || value.contains("\\") || value.contains(":") || value.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("附件路径无效");
        for (String part : value.split("/", -1)) {
            if (part.isBlank() || part.equals(".") || part.equals("..")) throw new IllegalArgumentException("附件路径无效");
        }
        return value;
    }
}
