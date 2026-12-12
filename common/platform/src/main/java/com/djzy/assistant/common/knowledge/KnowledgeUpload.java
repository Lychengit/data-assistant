package com.djzy.assistant.common.knowledge;

import java.util.UUID;

/** Metadata for one upload attempt and its stable document ID. */
public record KnowledgeUpload(String library, UUID documentId, UUID replacesDocumentId, String fileName,
        long sizeBytes, String userId,
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_DEFAULT)
        boolean acceptArchiveOnly, UUID attemptId) {

    public KnowledgeUpload(String library, UUID documentId, UUID replacesDocumentId, String fileName,
            long sizeBytes, String userId, boolean acceptArchiveOnly) {
        this(library, documentId, replacesDocumentId, fileName, sizeBytes, userId, acceptArchiveOnly, null);
    }

    public KnowledgeUpload(String library, UUID documentId, UUID replacesDocumentId, String fileName,
            long sizeBytes, String userId) {
        this(library, documentId, replacesDocumentId, fileName, sizeBytes, userId, false);
    }

    public static boolean supportsIndex(String name) {
        if (name == null) return false;
        var lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".pdf") || lower.endsWith(".xmind") || lower.endsWith(".md") || lower.endsWith(".markdown");
    }

    public static String storageKey(UUID documentId) {
        return "knowledge-documents/" + documentId;
    }

    public String objectKey() {
        String base = storageKey(documentId);
        return attemptId == null ? base : base + "-" + attemptId;
    }

    public static String fileName(String original) {
        if (original == null) throw new IllegalArgumentException("缺少文件名");
        String path = original.replace('\\', '/');
        String name = path.substring(path.lastIndexOf('/') + 1).trim();
        if (name.isBlank() || name.length() > 255 || name.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("文件名无效");
        return name;
    }
}
