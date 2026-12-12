package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.knowledge.KnowledgeUpload;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeUploadMapper {
    record RejectedUpload(UUID attemptId, String storageKey) {}

    void begin(@Param("upload") KnowledgeUpload upload, @Param("key") String key);
    String lockState(@Param("upload") KnowledgeUpload upload, @Param("key") String key);
    boolean hasReference(@Param("key") String key);
    void registered(@Param("id") UUID attemptId);
    void reject(@Param("id") UUID attemptId, @Param("key") String key);
    List<RejectedUpload> rejectedUploads();
    int deferCleanup(@Param("id") UUID attemptId, @Param("key") String key);
    void cleaned(@Param("id") UUID attemptId);
}
