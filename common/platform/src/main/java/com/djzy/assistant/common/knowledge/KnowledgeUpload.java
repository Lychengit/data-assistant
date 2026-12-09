package com.djzy.assistant.common.knowledge;

import java.util.UUID;

/** Metadata for a browser upload already saved in shared object storage. */
public record KnowledgeUpload(String library, UUID documentId, UUID replacesDocumentId, String fileName,
        long sizeBytes, String userId) {

    public static String storageKey(UUID documentId) {
        return "knowledge-documents/" + documentId;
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
