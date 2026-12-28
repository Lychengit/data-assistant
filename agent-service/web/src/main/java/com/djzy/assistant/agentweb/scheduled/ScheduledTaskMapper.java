package com.djzy.assistant.agentweb.scheduled;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface ScheduledTaskMapper {
    record Task(String id, long ownerId, String session, String name, String instruction, String timezone,
                String cron, String catchUp, OffsetDateTime next, boolean paused, long configRevision) {}

    record HistoryEntry(String runId, String planId, String name, String sessionId, String turnId,
                        OffsetDateTime scheduledAt, String state, String reason, Long configRevision) {}
    record OperationReceipt(String endpointCode, String targetId, OffsetDateTime committedAt) {}
    record RejectedConfirmation(long ownerId, String login, String session, String turn, String confirmId) {}

    record Run(String id, String taskId, long ownerId, String login, String session, String name, String instruction,
               String timezone, OffsetDateTime scheduled, boolean once, String state, int attempt,
               OffsetDateTime expires, OffsetDateTime deadline, String turn, String confirmId,
               String confirmSummary, boolean writeStarted, boolean writeUncertain, boolean writeAttempted,
               boolean completionObserved) {}

    OffsetDateTime now();
    Long ownerId(@Param("login") String login, @Param("session") String session);
    Long lockOwner(@Param("ownerId") long ownerId);
    boolean allowed(@Param("ownerId") long ownerId);
    List<Map<String, Object>> list(@Param("ownerId") long ownerId);
    List<Map<String, Object>> planHistory(@Param("ownerId") long ownerId, @Param("id") String id);
    OperationReceipt receipt(@Param("ownerId") long ownerId, @Param("operationId") String operationId);
    int insertReceipt(@Param("ownerId") long ownerId, @Param("operationId") String operationId,
                      @Param("endpointCode") String endpointCode, @Param("targetId") String targetId);
    HistoryEntry historyCursor(@Param("ownerId") long ownerId, @Param("id") String id, @Param("planId") String planId);
    List<HistoryEntry> historyPage(@Param("ownerId") long ownerId, @Param("planId") String planId,
                                  @Param("before") HistoryEntry before, @Param("limit") int limit);
    Task lockTask(@Param("id") String id, @Param("ownerId") long ownerId);
    Task due();
    int insertTask(Task task);
    int modifyTask(Task task);
    int advance(@Param("task") Task task, @Param("next") OffsetDateTime next);
    int rebind(@Param("id") String id, @Param("ownerId") long ownerId, @Param("previous") String previous,
               @Param("session") String session);
    int deleteTask(@Param("id") String id, @Param("ownerId") long ownerId);
    int cancelQueued(@Param("id") String id, @Param("ownerId") long ownerId);
    int insertRun(@Param("runId") String runId, @Param("task") Task task, @Param("scheduled") OffsetDateTime scheduled);
    int skipped(@Param("id") String id, @Param("ownerId") long ownerId, @Param("from") OffsetDateTime from);
    Run take(@Param("proof") String proof, @Param("budget") long budget);
    Run takeConfirmation(@Param("run") Run run, @Param("proof") String proof, @Param("approved") boolean approved);
    Run pending(@Param("login") String login, @Param("session") String session);
    boolean scheduledConfirmation(@Param("login") String login, @Param("session") String session,
                                  @Param("confirmId") String confirmId);
    List<RejectedConfirmation> rejections(@Param("login") String login, @Param("session") String session);
    int released(RejectedConfirmation card);
    int bindTurn(@Param("run") Run run, @Param("turn") String turn, @Param("session") String session);
    String targetSession(@Param("run") Run run);
    int running(@Param("run") Run run);
    int observedCompletion(@Param("run") Run run);
    OffsetDateTime renew(@Param("run") Run run, @Param("proof") String proof);
    boolean authorized(@Param("run") Run run);
    List<Run> expired();
    int defer(@Param("run") Run run, @Param("reason") String reason);
    int retryExpired(@Param("run") Run run);
    String settle(@Param("run") Run run, @Param("state") String state, @Param("reason") String reason,
               @Param("confirmId") String confirmId, @Param("summary") String summary);
    List<Map<String, Object>> chat(@Param("login") String login, @Param("session") String session);
    String revision(@Param("login") String login, @Param("session") String session);
    int recordAnalysis(@Param("run") Run run, @Param("session") String session, @Param("turn") String turn,
                       @Param("sources") String sources);
    int recordDelivery(@Param("run") Run run, @Param("session") String session, @Param("turn") String turn,
                       @Param("delivery") String delivery);
    String analysisSources(@Param("run") Run run);
    boolean executing(@Param("run") Run run, @Param("session") String session, @Param("turn") String turn);
    int attach(@Param("run") Run run, @Param("session") String session, @Param("turn") String turn);

    Run unresolved(@Param("id") String id, @Param("ownerId") long ownerId);
    int resolve(@Param("run") Run run, @Param("note") String note);
}
