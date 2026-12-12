package com.djzy.assistant.knowledge;

import java.util.Map;
import java.util.List;
import java.util.UUID;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface KnowledgeTaskMapper {
    String lockDocument(@Param("library") String library, @Param("documentId") UUID documentId);
    boolean hasUnfinished(@Param("documentId") UUID documentId);
    int enqueue(@Param("documentId") UUID documentId, @Param("kind") String kind,
                @Param("requestedBy") String requestedBy, @Param("detail") String detail);
    Map<String,Object> next(@Param("kinds") List<String> kinds);
    Map<String,Object> staleByAge(@Param("seconds") long seconds);
    List<Map<String,Object>> uncertainTasks();
    Map<String,Object> takeRelationRecoveryCandidate();
    int touchUncertain(@Param("id") long id, @Param("executionId") UUID executionId, @Param("reason") String reason);
    Map<String,Object> lockOwned(@Param("id") long id, @Param("executionId") UUID executionId, @Param("state") String state);
    Map<String,Object> parseSource(@Param("id") long id, @Param("executionId") UUID executionId);
    Map<String,Object> pendingDocumentIndex();
    Map<String,Object> documentIndexSource(@Param("id") long id, @Param("executionId") UUID executionId);
    Map<String,Object> pageSource(@Param("library") String library, @Param("documentId") UUID documentId);
    Map<String,Object> pendingRelationIndex();
    Map<String,Object> relationIndexSource(@Param("id") long id, @Param("executionId") UUID executionId);
    int claim(@Param("id") long id, @Param("executionId") UUID executionId, @Param("workerId") String workerId);
    int heartbeat(@Param("id") long id, @Param("executionId") UUID executionId);
    int setParseTarget(@Param("id") long id, @Param("executionId") UUID executionId, @Param("storageKey") String storageKey);
    int reconcile(@Param("id") long id, @Param("executionId") UUID executionId,
                  @Param("reconciliationId") UUID reconciliationId, @Param("reason") String reason);
    int finish(@Param("id") long id, @Param("executionId") UUID executionId,
               @Param("state") String state, @Param("reason") String reason);
    int resolve(@Param("id") long id, @Param("reconciliationId") UUID reconciliationId,
                @Param("state") String state, @Param("reason") String reason);
    int retry(@Param("id") long id, @Param("reconciliationId") UUID reconciliationId);
    int retryParseWithoutTarget(@Param("id") long id, @Param("reconciliationId") UUID reconciliationId);
    int retryMissingParseObject(@Param("id") long id, @Param("reconciliationId") UUID reconciliationId,
                                @Param("storageKey") String storageKey);
    int retryMissingPageIndex(@Param("id") long id,@Param("reconciliationId") UUID reconciliationId);
    int cancelMissingPageIndexForDeletion(@Param("id") long id, @Param("reconciliationId") UUID reconciliationId);
    int retryPageCleanup(@Param("id") long id,@Param("reconciliationId") UUID reconciliationId);
    int retryMaintenanceBetweenSteps(@Param("id") long id,@Param("reconciliationId") UUID reconciliationId);
    int retryMaintenanceAfterCleanup(@Param("id") long id,@Param("reconciliationId") UUID reconciliationId,@Param("step") String step);
    int observeMaintenance(@Param("id") long id, @Param("executionId") UUID executionId, @Param("step") String step,
                           @Param("observation") String observation, @Param("reason") String reason, @Param("actor") String actor);
    int setCleanupStep(@Param("id") long id,@Param("executionId") UUID executionId,@Param("step") String step);
    Map<String,Object> pageCleanupDocument(@Param("library") String library,@Param("documentId") UUID documentId);
    List<Map<String,Object>> pageCleanupDocuments(@Param("library") String library,@Param("documentIds") List<String> documentIds);
    boolean hasPageCleanupFor(@Param("documentId") UUID documentId,@Param("indexId") String indexId);
    Map<String,Object> lockPageCleanup(@Param("id") long id,@Param("executionId") UUID executionId);
    List<String> pageIndexLibraries(@Param("shard") int shard,@Param("shards") int shards);
    int succeed(@Param("id") long id, @Param("executionId") UUID executionId, @Param("state") String state);
    int saveParse(@Param("documentId") UUID documentId, @Param("storageKey") String storageKey);
    int failParse(@Param("documentId") UUID documentId, @Param("reason") String reason);
    int saveRelation(@Param("documentId") UUID documentId, @Param("status") String status);
    int failRelation(@Param("documentId") UUID documentId, @Param("reason") String reason);
    int failDocumentIndex(@Param("documentId") UUID documentId, @Param("reason") String reason);
    int saveDocumentIndex(@Param("documentId") UUID documentId, @Param("indexId") String indexId);
}
