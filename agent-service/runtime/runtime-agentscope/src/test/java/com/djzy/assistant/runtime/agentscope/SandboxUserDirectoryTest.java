package com.djzy.assistant.runtime.agentscope;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class SandboxUserDirectoryTest {
    @Test
    void 身份里有特殊字符时_不会互相撞到同一个目录_也跳不出暂存根() {
        Path root = Path.of("target", "sandbox-artifacts");
        Path at = root.resolve(SandboxUserDirectory.dirNameFor("alice@corp.com"));
        Path hash = root.resolve(SandboxUserDirectory.dirNameFor("alice#corp.com"));
        assertNotEquals(at, hash);
        Path evil = root.resolve(SandboxUserDirectory.dirNameFor("../../etc"));
        assertTrue(evil.normalize().startsWith(root.normalize()));
        assertFalse(evil.equals(root));
    }
}
