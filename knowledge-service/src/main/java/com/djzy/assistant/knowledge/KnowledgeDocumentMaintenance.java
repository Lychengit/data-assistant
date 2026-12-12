package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import com.xxl.job.core.handler.annotation.XxlJob;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class KnowledgeDocumentMaintenance {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeDocumentMaintenance.class);
    private final KnowledgeTasks tasks;
    private final KnowledgeTaskMapper taskMapper;
    private final KnowledgeTaskHeartbeat heartbeat;
    private final KnowledgeDeletionMapper deletion;
    private final KnowledgeReprocessMapper reprocess;
    private final KnowledgeIndexCleanup indexes;
    private final ObjectStorage storage;
    private final SqlSessionFactory sessions;
    private final TransactionTemplate updates;
    private final KnowledgeLibraryLifecycle libraries;
    private final String workerId = "document-maintenance-" + UUID.randomUUID();

    public KnowledgeDocumentMaintenance(KnowledgeTasks tasks, KnowledgeTaskMapper taskMapper, KnowledgeTaskHeartbeat heartbeat,
            KnowledgeDeletionMapper deletion, KnowledgeReprocessMapper reprocess, KnowledgeIndexCleanup indexes,
            ObjectStorage storage, SqlSessionFactory sessions, PlatformTransactionManager transactionManager, KnowledgeLibraryLifecycle libraries) {
        this.tasks = tasks;
        this.taskMapper = taskMapper;
        this.heartbeat = heartbeat;
        this.deletion = deletion;
        this.reprocess = reprocess;
        this.indexes = indexes;
        this.storage = storage;
        this.sessions = sessions;
        this.updates = new TransactionTemplate(transactionManager);
        this.libraries = libraries;
    }

    @XxlJob("knowledgeDocumentMaintenance")
    // 先领取待处理的维护任务，再从上一次记录的步骤继续，等外部操作结束后写回进度。
    public void processNext() {
        try {
            libraries.advance();
        } catch (KnowledgeDocuments.Conflict e) {
            log.debug("知识库删除等待资料任务释放");
        }
        var task = tasks.claimMaintenance(workerId);
        if (task == null) return;
        try (var watch = heartbeat.watch(task); var session = sessions.openSession(true)) {
            // This is the same document lock used by historical index cleanup.
            var locking = session.getMapper(KnowledgeDeletionMapper.class);
            UUID id = task.documentId();
            if (!locking.tryLock(id)) {
                tasks.markReconcile(task.id(), task.executionId(), "等待同一资料的清理操作结束");
                return;
            }
            try {
                process(task);
            } finally {
                locking.unlock(id);
            }
        } catch (OwnershipLost e) {
            log.debug("资料维护任务执行权已变化 taskId={}", task.id());
        } catch (RuntimeException e) {
            recordFailure(task, e);
        }
    }

    private void process(KnowledgeTasks.Claimed task) {
        UUID id = task.documentId();
        var owner = updates.execute(tx -> lockOwned(task));
        String library = (String) owner.get("library_code");
        boolean deleting = KnowledgeTasks.DELETE_DOCUMENT.equals(task.kind());
        var doc = deleting ? deletion.get(library, id) : reprocess.get(library, id);
        if (doc == null || !(deleting ? "deleting".equals(doc.get("deletion_state")) : "preparing".equals(doc.get("reprocess_state"))))
            throw new IllegalStateException("资料当前状态不允许执行维护任务");

        String selection = deleting ? "full" : (String) doc.get("reprocess_kind");
        boolean full = "full".equals(selection);
        String prefix = deleting ? "deletion_" : "reprocess_";

        if (!Boolean.TRUE.equals(doc.get(prefix + "relation_done"))) {
            Runnable remove = (full || "relation".equals(selection)) && KnowledgeIndexCleanup.hasRelation(doc)
                    ? () -> indexes.removeRelation(library, id) : null;
            step(task, "relation", remove, () -> deleting ? deletion.markRelationDone(id) : reprocess.relationDone(id));
        }
        if (!Boolean.TRUE.equals(doc.get(prefix + "page_done"))) {
            String pageId = (full || "document".equals(selection)) && KnowledgeIndexCleanup.hasPage(doc)
                    ? pageTarget(task, library, doc, deleting) : null;
            Runnable remove = pageId == null ? null : () -> indexes.removePage(library, id, pageId);
            step(task, "document", remove, () -> deleting ? deletion.markPageDone(id) : reprocess.pageDone(id));
        }
        String filesDone = deleting ? "deletion_files_done" : "reprocess_parsed_done";
        if (!Boolean.TRUE.equals(doc.get(filesDone))) {
            String parsed = (String) doc.get("parsed_storage_key");
            Runnable remove = deleting || (full && "xmind".equals(doc.get("content_format")) && parsed != null) ? () -> {
                if (parsed != null) storage.delete(parsed);
                if (deleting) storage.delete((String) doc.get("storage_key"));
            } : null;
            step(task, "files", remove, () -> deleting ? deletion.markFilesDone(id) : reprocess.parsedDone(id));
        }
        complete(task, library, deleting, selection);
    }

    public record CleanupCheck(String status, String message) {}

    public CleanupCheck reviewCleanup(String library, UUID document, long taskId, UUID execution, String actor) {
        if (library == null || document == null || taskId < 1 || execution == null || actor == null || actor.isBlank())
            throw new IllegalArgumentException("缺少清理任务信息");
        var record = updates.execute(tx -> taskMapper.lockOwned(taskId, execution, "reconcile"));
        if (record == null || !library.equals(record.get("library_code")) || !document.equals(record.get("document_id"))
                || !(record.get("cleanup_step") instanceof String step)
                || !(KnowledgeTasks.DELETE_DOCUMENT.equals(record.get("kind")) || KnowledgeTasks.REPROCESS_DOCUMENT.equals(record.get("kind"))))
            throw new KnowledgeDocuments.Conflict("待核实任务已经变化，请刷新资料状态");
        return checkCleanup(taskId, execution, document, library, KnowledgeTasks.DELETE_DOCUMENT.equals(record.get("kind")), step, actor);
    }

    /** 自动扫描只登记已完成步骤。管理员可在证实目标仍存在后继续原清理任务。 */
    String reconcileCleanup(long taskId, UUID execution, UUID document, String library, boolean deleting, String step) {
        return checkCleanup(taskId, execution, document, library, deleting, step, null).message();
    }

    private CleanupCheck checkCleanup(long taskId, UUID execution, UUID document, String library, boolean deleting, String step, String actor) {
        try (var session = sessions.openSession(true)) {
            var lock = session.getMapper(KnowledgeDeletionMapper.class);
            if (!lock.tryLock(document)) return recordCheck(taskId, execution, step, "busy", "上一执行者仍持有资料清理锁，请等待", actor);
            try {
                var doc = deleting ? deletion.get(library, document) : reprocess.get(library, document);
                if (doc == null) return new CleanupCheck("changed", "资料状态已变化，请核对维护记录");
                String outcome;
                try {
                    outcome = "files".equals(step) ? observeFiles(doc, deleting) : indexes.observe(step, library, document, doc);
                } catch (RuntimeException e) {
                    log.warn("资料清理步骤暂不可核实 taskId={} step={} type={}", taskId, step, e.getClass().getSimpleName());
                    outcome = "unknown";
                }
                if ("busy".equals(outcome))
                    return recordCheck(taskId, execution, step, outcome, "索引组件仍有操作，请等待本次清理结束", actor);
                if ("present".equals(outcome)) {
                    if (actor == null) return recordCheck(taskId, execution, step, outcome, "清理目标仍存在，管理员可核实并继续原清理任务", null);
                    return updates.execute(tx -> {
                        if (taskMapper.observeMaintenance(taskId, execution, step, "present", null, actor) != 1)
                            return new CleanupCheck("changed", "任务状态已变化，请刷新后查看");
                        requireUpdated(taskMapper.retryMaintenanceAfterCleanup(taskId, execution, step));
                        return new CleanupCheck("queued", "已确认目标仍存在，原清理任务已重新排队");
                    });
                }
                if (!"deleted".equals(outcome))
                    return recordCheck(taskId, execution, step, "unknown", "暂无法确定清理目标的状态，请检查对应组件或对象存储后再次核实", actor);
                return updates.execute(tx -> {
                    var owned = taskMapper.lockOwned(taskId, execution, "reconcile");
                    if (owned == null || !step.equals(owned.get("cleanup_step")))
                        return new CleanupCheck("changed", "任务状态已变化，请刷新后查看");
                    int updated = switch (step) {
                        case "relation" -> deleting ? deletion.markRelationDone(document) : reprocess.relationDone(document);
                        case "document" -> deleting ? deletion.markPageDone(document) : reprocess.pageDone(document);
                        case "files" -> deleting ? deletion.markFilesDone(document) : reprocess.parsedDone(document);
                        default -> throw new IllegalStateException("未知清理步骤");
                    };
                    requireUpdated(updated);
                    requireUpdated(taskMapper.observeMaintenance(taskId, execution, step, "deleted", null, actor));
                    requireUpdated(taskMapper.retryMaintenanceAfterCleanup(taskId, execution, step));
                    return new CleanupCheck("continued", "已确认这一步清理完成，任务将继续处理后续步骤");
                });
            } finally {
                lock.unlock(document);
            }
        }
    }

    private CleanupCheck recordCheck(long taskId, UUID execution, String step, String observation, String reason, String actor) {
        return taskMapper.observeMaintenance(taskId, execution, step, observation, reason, actor) == 1
                ? new CleanupCheck(observation, reason) : new CleanupCheck("changed", "任务状态已变化，请刷新后查看");
    }

    private String observeFiles(Map<String, Object> doc, boolean deleting) {
        if (deleting && !(doc.get("storage_key") instanceof String)) return "unknown";
        return missingOrUnset((String) doc.get("parsed_storage_key"))
                && (!deleting || missingOrUnset((String) doc.get("storage_key"))) ? "deleted" : "present";
    }

    private boolean missingOrUnset(String key) {
        return key == null || !storage.exists(key) && !storage.list(key).contains(key);
    }

    private String pageTarget(KnowledgeTasks.Claimed task, String library, Map<String,Object> doc, boolean deleting) {
        UUID id = task.documentId();
        if (doc.get("pageindex_id") instanceof String existing) return existing;
        String found = indexes.findPageId(library, id);
        if (found != null) {
            updates.executeWithoutResult(tx -> {
                lockOwned(task);
                requireUpdated(deleting ? deletion.setPageId(id, found) : reprocess.setPageId(id, found));
            });
        }
        return found;
    }

    // 先登记即将执行的清理步骤，提交事务后再调用组件，最后凭领取编号记录完成。
    private void step(KnowledgeTasks.Claimed task, String name, Runnable action, IntSupplier recordDone) {
        if (action != null) {
            updates.executeWithoutResult(tx -> {
                lockOwned(task);
                requireUpdated(taskMapper.setCleanupStep(task.id(), task.executionId(), name));
            });
            action.run();
        }
        updates.executeWithoutResult(tx -> {
            lockOwned(task);
            requireUpdated(recordDone.getAsInt());
            if (action != null) requireUpdated(taskMapper.setCleanupStep(task.id(), task.executionId(), null));
        });
    }

    private void complete(KnowledgeTasks.Claimed task, String library, boolean deleting, String selection) {
        updates.executeWithoutResult(tx -> {
            var owner = lockOwned(task);
            UUID id = task.documentId();
            if (deleting) {
                requireUpdated(deletion.markDeleted(id));
            } else {
                var doc = reprocess.get(library, id);
                if (doc == null) throw new IllegalStateException("重新处理资料不存在");
                requireUpdated(reprocess.finish(id));
                enqueueRebuild(id, (String) owner.get("requested_by"), selection, doc);
            }
            requireUpdated(taskMapper.succeed(task.id(), task.executionId(), "running"));
        });
    }

    private void enqueueRebuild(UUID id, String user, String selection, Map<String,Object> doc) {
        boolean full = "full".equals(selection);
        if (full && "xmind".equals(doc.get("content_format")))
            requireUpdated(taskMapper.enqueue(id, "parse", user, "{}"));
        if ((full || "relation".equals(selection)) && Boolean.TRUE.equals(doc.get("relation_enabled")))
            requireUpdated(taskMapper.enqueue(id, "relation_index", user, "{}"));
        if ((full || "document".equals(selection)) && Boolean.TRUE.equals(doc.get("document_enabled")))
            requireUpdated(taskMapper.enqueue(id, "document_index", user, "{\"pageTaskScoped\":true}"));
    }

    private void recordFailure(KnowledgeTasks.Claimed task, RuntimeException error) {
        log.warn("资料维护执行中断 taskId={} documentId={} type={}", task.id(), task.documentId(), error.getClass().getSimpleName());
        updates.executeWithoutResult(tx -> {
            var row = taskMapper.lockOwned(task.id(), task.executionId(), "running");
            if (row == null) return;
            if (row.get("cleanup_step") != null && !(error instanceof InternalModelClient.RequestNotSent)) {
                tasks.markReconcile(task.id(), task.executionId(), "外部清理结果待确认");
                return;
            }
            String reason = error instanceof InternalModelClient.RequestNotSent ? error.getMessage() : "资料处理失败，请查看状态后重试";
            requireUpdated(taskMapper.setCleanupStep(task.id(), task.executionId(), null));
            int changed = KnowledgeTasks.DELETE_DOCUMENT.equals(task.kind()) ? deletion.markFailed(task.documentId(), reason)
                    : reprocess.fail(task.documentId(), reason);
            requireUpdated(changed);
            requireUpdated(taskMapper.finish(task.id(), task.executionId(), "failed", reason));
        });
    }

    private Map<String,Object> lockOwned(KnowledgeTasks.Claimed task) {
        var row = taskMapper.lockOwned(task.id(), task.executionId(), "running");
        if (row == null || !task.kind().equals(row.get("kind"))) throw new OwnershipLost();
        return row;
    }

    private static void requireUpdated(int count) {
        if (count != 1) throw new IllegalStateException("资料或任务状态已变化");
    }

    private static final class OwnershipLost extends RuntimeException {}
}
