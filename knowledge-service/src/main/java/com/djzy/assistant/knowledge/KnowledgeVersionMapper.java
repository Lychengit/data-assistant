package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeVersionMapper {
    String lockReady(@Param("library") String library, @Param("id") UUID id);
    int retireCurrent(@Param("group") UUID group);
    int activate(@Param("id") UUID id);
}
