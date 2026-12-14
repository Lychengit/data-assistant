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

    /** 固定长度的子目录名，不受文件系统大小写规则或用户输入中的分隔符影响。 */
    static String digest(String text) {
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            byte[] hashed = sha.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hashed.length * 2);
            for (byte b : hashed) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("无法生成沙箱隔离目录", e);
        }
    }
}
