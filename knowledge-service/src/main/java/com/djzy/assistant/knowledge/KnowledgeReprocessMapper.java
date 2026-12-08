package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeReprocessMapper {
    Map<String,Object> get(@Param("library") String library,@Param("id") UUID id);
    int begin(@Param("library") String library,@Param("id") UUID id,@Param("kind") String kind);
    int resume(@Param("library") String library,@Param("id") UUID id,@Param("kind") String kind);
    int setPageId(@Param("id") UUID id,@Param("pageId") String pageId);
    int relationDone(@Param("id") UUID id);
    int pageDone(@Param("id") UUID id);
    int parsedDone(@Param("id") UUID id);
    int finish(@Param("id") UUID id);
    int finishAndEnqueueParse(@Param("id") UUID id);
    int fail(@Param("id") UUID id,@Param("reason") String reason);
}
