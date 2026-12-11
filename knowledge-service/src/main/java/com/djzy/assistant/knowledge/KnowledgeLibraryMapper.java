package com.djzy.assistant.knowledge;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
interface KnowledgeLibraryMapper {
    String lock(@Param("library") String library);
    int requestDeletion(@Param("library") String library, @Param("revision") long revision, @Param("user") String user);
    Pending next();
    String readyDocument(@Param("library") String library);
    void defer(@Param("library") String library);
    void recordNewVersion(@Param("library") String library);
    void cancelWaitingIndexes(@Param("library") String library);
    boolean hasDocuments(@Param("library") String library);
    boolean hasFailedDeletion(@Param("library") String library);
    int markFailed(@Param("library") String library);
    int markDeleted(@Param("library") String library);
    void removeRoles(@Param("library") String library);
    void disableDirectories(@Param("library") String library);

    record Pending(String code, String user) {}
}
