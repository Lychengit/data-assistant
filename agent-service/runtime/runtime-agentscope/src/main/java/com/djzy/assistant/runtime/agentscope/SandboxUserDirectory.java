package com.djzy.assistant.runtime.agentscope;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** 为用户工件目录生成稳定且不跨目录的名称。 */
final class SandboxUserDirectory {
    private static final String ANONYMOUS = "_anonymous";
    private SandboxUserDirectory() {}

    static String dirNameFor(String userId) {
        String identity = (userId == null || userId.isBlank()) ? ANONYMOUS : userId;
        String usable = identity.replaceAll("[^A-Za-z0-9_-]", "_");
        boolean lossless = !usable.isBlank() && usable.equals(identity) && usable.length() <= 64;
        return lossless ? usable : usable + "-" + digest(identity).substring(0, 12);
    }

    private static String digest(String text) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] hashed = sha.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            // 只可能发生在「本机没有 SHA-256」这种不可能的情况；退回长度，至少不会撞成同一个目录。
            return String.format("%012x", (long) text.hashCode());
        }
    }
}
