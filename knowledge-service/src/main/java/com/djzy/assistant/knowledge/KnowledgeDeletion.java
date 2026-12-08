package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.util.UUID;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Persists each deletion step so an interrupted request can be explicitly retried. */
@Service
public class KnowledgeDeletion {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeDeletion.class);
    private final SqlSessionFactory sessions;
    private final KnowledgeIndexCleanup indexes;
    private final ObjectStorage storage;

    public KnowledgeDeletion(SqlSessionFactory sessions, KnowledgeIndexCleanup indexes, ObjectStorage storage) {
        this.sessions=sessions; this.indexes=indexes; this.storage=storage;
    }

    public void delete(String library, UUID id) {
        if (library==null || library.isBlank() || id==null) throw new IllegalArgumentException("缺少资料标识");
        // The session owns a PostgreSQL session lock; no database transaction is held during remote calls.
        try (var session=sessions.openSession(true)) {
            var db=session.getMapper(KnowledgeDeletionMapper.class);
            if (!db.tryLock(id)) throw new IllegalStateException("资料正在处理删除，请稍后查看状态");
            try {
                var doc=db.get(library,id);
                if (doc==null) throw new IllegalArgumentException("资料不存在");
                if ("deleted".equals(doc.get("deletion_state"))) return;
                if (db.markDeleting(library,id)!=1) throw new IllegalStateException("资料状态不允许删除");
                // An indexer may have held the row lock while markDeleting waited.
                // Read again after the state change to capture its final object keys and index ID.
                doc=db.get(library,id);
                try {
                    if (!Boolean.TRUE.equals(doc.get("deletion_relation_done"))) {
                        if (KnowledgeIndexCleanup.hasRelation(doc)) {
                            indexes.removeRelation(library,id);
                        }
                        if (db.markRelationDone(id)!=1) throw new IllegalStateException("无法记录关系索引清理状态");
                    }
                    if (!Boolean.TRUE.equals(doc.get("deletion_page_done"))) {
                        if (KnowledgeIndexCleanup.hasPage(doc)) {
                            String pageId=(String)doc.get("pageindex_id");
                            if (pageId==null) {
                                pageId=indexes.findPageId(library,id);
                                if (pageId!=null && db.setPageId(id,pageId)!=1) throw new IllegalStateException("无法记录文档索引标识");
                            }
                            if (pageId!=null) {
                                indexes.removePage(library,id,pageId);
                            }
                        }
                        if (db.markPageDone(id)!=1) throw new IllegalStateException("无法记录文档索引清理状态");
                    }
                    if (!Boolean.TRUE.equals(doc.get("deletion_files_done"))) {
                        var parsed=(String)doc.get("parsed_storage_key");
                        if (parsed!=null) storage.delete(parsed);
                        storage.delete((String)doc.get("storage_key"));
                        if (db.markFilesDone(id)!=1) throw new IllegalStateException("无法记录文件清理状态");
                    }
                    if (db.markDeleted(id)!=1) throw new IllegalStateException("无法完成资料删除");
                } catch (Exception e) {
                    log.warn("资料删除失败 documentId={} type={}",id,e.getClass().getSimpleName());
                    db.markFailed(id,"删除未完成，请检查索引服务及存储后重试");
                    throw new IllegalStateException("资料删除未完成，可查看状态后重试",e);
                }
            } finally { db.unlock(id); }
        }
    }
}
