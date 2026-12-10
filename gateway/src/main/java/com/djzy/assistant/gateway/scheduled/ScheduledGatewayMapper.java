package com.djzy.assistant.gateway.scheduled;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScheduledGatewayMapper {
    record Access(String owner, String session, String proofHash) {}
    Access access(@Param("runId") String runId, @Param("attempt") int attempt, @Param("preparation") boolean preparation);
    int beginWrite(@Param("runId") String runId, @Param("attempt") int attempt);
    int endWrite(@Param("runId") String runId, @Param("attempt") int attempt, @Param("uncertain") boolean uncertain);
}
