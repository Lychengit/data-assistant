package com.djzy.assistant.management.skill;

import com.djzy.assistant.common.skill.SkillScriptArchive;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class SkillScriptArchiveTest {
    private final SkillScriptArchive archive = new SkillScriptArchive();

    @Test void 单脚本与多脚本无需指定入口() throws Exception {
        var single = archive.inspect("analysis.py", bytes("print(1)"));
        assertArrayEquals(bytes("print(1)"), single.files().get("analysis.py"));
        var multiple = archive.inspect("scripts.zip", zip(Map.of("job/main.py", "import helper", "job/helper.py", "pass")));
        assertEquals(2, multiple.files().size());
        assertArrayEquals(bytes("pass"), multiple.files().get("job/helper.py"));
    }

    @Test void 多脚本没有固定入口也可通过检查() throws Exception {
        var result = archive.inspect("scripts.zip", zip(Map.of("a.py", "pass", "b.py", "pass")));
        assertEquals(2, result.files().size());
    }

    @Test void 路径穿越与无脚本附件拒绝() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> archive.inspect("a.zip", zip(Map.of("../bad.py", "pass"))));
        assertThrows(IllegalArgumentException.class, () -> archive.inspect("a.py", new byte[SkillScriptArchive.MAX_UPLOAD + 1]));
        assertThrows(IllegalArgumentException.class, () -> archive.inspect("a.zip", zip(Map.of("x\\bad.py", "pass"))));
        assertThrows(IllegalArgumentException.class, () -> archive.inspect("a.zip", zip(Map.of("readme.txt", "hello"))));
        assertThrows(IllegalArgumentException.class, () -> archive.inspect("a.exe", bytes("x")));
    }

    private static byte[] bytes(String value) { return value.getBytes(StandardCharsets.UTF_8); }
    private static byte[] zip(Map<String, String> files) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            for (var entry : files.entrySet()) {
                zip.putNextEntry(new ZipEntry(entry.getKey()));
                zip.write(bytes(entry.getValue()));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
