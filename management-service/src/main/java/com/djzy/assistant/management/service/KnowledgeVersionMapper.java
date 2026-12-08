package com.djzy.assistant.management.service;

import java.util.UUID;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeVersionMapper {
    String lockActive(@Param("library") String library, @Param("id") UUID id);
    int stagedCount(@Param("group") UUID group);
    int nextVersion(@Param("group") UUID group);
    int enqueueParse(@Param("id") UUID id, @Param("user") String user);
    int retryIndex(@Param("library") String library, @Param("id") UUID id, @Param("relation") boolean relation);
    int stage(@Param("id") UUID id, @Param("group") UUID group, @Param("version") int version);
    String lockGroup(@Param("library") String library, @Param("id") UUID id);
    String findGroup(@Param("library") String library, @Param("id") UUID id);
    List<String> lockGroupMembers(@Param("library") String library, @Param("group") UUID group);
    boolean hasGroupTasks(@Param("library") String library, @Param("group") UUID group);
    boolean hasDocumentTasks(@Param("id") UUID id);
    List<Map<String,Object>> activeTasks(@Param("library") String library);
    String lockDocument(@Param("library") String library, @Param("id") UUID id);
    int markGroupDeleting(@Param("library") String library, @Param("group") UUID group);
    List<String> deletionTargets(@Param("library") String library, @Param("group") UUID group);
    int markNoncurrentDeleting(@Param("library") String library, @Param("id") UUID id);
    int attachDirectorySource(@Param("id") UUID id,@Param("sourceId") UUID sourceId,@Param("relative") String relative,@Param("revision") long revision,@Param("modified") long modified);
}
