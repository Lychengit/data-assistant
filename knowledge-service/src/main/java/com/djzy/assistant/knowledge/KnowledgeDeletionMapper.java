package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeDeletionMapper {
    boolean tryLock(@Param("id") UUID id);
    boolean unlock(@Param("id") UUID id);
    Map<String,Object> get(@Param("library") String library, @Param("id") UUID id);
    int markDeleting(@Param("library") String library, @Param("id") UUID id);
    int setPageId(@Param("id") UUID id, @Param("pageId") String pageId);
    int markRelationDone(@Param("id") UUID id);
    int markPageDone(@Param("id") UUID id);
    int markFilesDone(@Param("id") UUID id);
    int markDeleted(@Param("id") UUID id);
    int markFailed(@Param("id") UUID id, @Param("reason") String reason);
}
