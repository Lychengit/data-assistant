package com.djzy.assistant.management.service;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeDirectoryMapper {
    int libraryCount(@Param("library") String library);
    String lockLibrary(@Param("library") String library);
    void updateLibraryRevision(@Param("library") String library);
    int remove(@Param("library") String library, @Param("id") UUID id, @Param("revision") long revision);
    int restore(@Param("library") String library, @Param("id") UUID id, @Param("revision") long revision);
    int insert(@Param("id") UUID id,@Param("library") String library,@Param("name") String name,@Param("root") String root,@Param("enabled") boolean enabled,@Param("user") String user);
    int update(@Param("id") UUID id,@Param("library") String library,@Param("name") String name,@Param("root") String root,
            @Param("enabled") boolean enabled,@Param("revision") long revision);
    List<Map<String,Object>> list(@Param("library") String library, @Param("includeRemoved") boolean includeRemoved);
    int currentRevision(@Param("library") String library,@Param("id") UUID id,@Param("revision") long revision);
    List<Map<String,Object>> imported(@Param("library") String library,@Param("id") UUID id,@Param("revision") long revision);
}
