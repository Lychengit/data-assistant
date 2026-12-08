package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeDirectoryMapper {
    String root(@Param("library") String library,@Param("id") UUID id,@Param("revision") long revision);
}
