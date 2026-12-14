package com.djzy.assistant.gateway.scheduled;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScheduledGatewayMapper {
    record Access(long ownerId, String username, String session, String proofHash) {}
    Access access(@Param("runId") String runId, @Param("attempt") int attempt, @Param("preparation") boolean preparation);
    int beginWrite(@Param("runId") String runId, @Param("attempt") int attempt, @Param("ownerId") long ownerId,
                   @Param("username") String username, @Param("session") String session);
    int endWrite(@Param("runId") String runId, @Param("attempt") int attempt, @Param("ownerId") long ownerId,
                 @Param("uncertain") boolean uncertain);
}
