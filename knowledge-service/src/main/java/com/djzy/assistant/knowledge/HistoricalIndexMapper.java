package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface HistoricalIndexMapper {
    Map<String,Object> next(@Param("relation") boolean relation, @Param("shardIndex") int shardIndex, @Param("shardTotal") int shardTotal);
    Map<String,Object> get(@Param("id") UUID id);
    int done(@Param("id") UUID id, @Param("relation") boolean relation);
    int failed(@Param("id") UUID id, @Param("reason") String reason);
}
