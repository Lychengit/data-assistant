package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeSearchMapper {
    boolean allowed(@Param("user") String user, @Param("library") String library, @Param("capability") String capability);
    String currentSourceName(@Param("id") UUID id, @Param("library") String library, @Param("capability") String capability);
}
