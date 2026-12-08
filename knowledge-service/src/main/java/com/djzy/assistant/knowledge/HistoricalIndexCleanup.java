package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Cleans retired indexes without deleting historical source files. */
@Service
public class HistoricalIndexCleanup {
    private static final Logger log=LoggerFactory.getLogger(HistoricalIndexCleanup.class);
    private final SqlSessionFactory sessions;
    private final KnowledgeIndexCleanup indexes;
    public HistoricalIndexCleanup(SqlSessionFactory sessions,KnowledgeIndexCleanup indexes) {
        this.sessions=sessions; this.indexes=indexes;
    }
    public void processNext(boolean relation,int shardIndex,int shardTotal) {
        if(shardTotal<1 || shardIndex<0 || shardIndex>=shardTotal) throw new IllegalArgumentException("无效的任务分片");
        try(var session=sessions.openSession(true)) {
            var db=session.getMapper(HistoricalIndexMapper.class);
            var locks=session.getMapper(KnowledgeDeletionMapper.class);
            var candidate=db.next(relation,shardIndex,shardTotal);
            if(candidate==null) return;
            UUID id=(UUID)candidate.get("id");
            if(!locks.tryLock(id)) return;
            try {
                var doc=db.get(id);
                if(doc==null || !(relation ? KnowledgeIndexCleanup.hasRelation(doc) : KnowledgeIndexCleanup.hasPage(doc))) return;
                try {
                    String library=(String)doc.get("library_code");
                    if(relation) indexes.removeRelation(library,id);
                    else {
                        String pageId=(String)doc.get("pageindex_id");
                        if(pageId==null) throw new IllegalStateException("缺少文档索引标识");
                        indexes.removePage(library,id,pageId);
                    }
                    db.done(id,relation);
                } catch(Exception e) {
                    log.warn("历史索引清理失败 documentId={} type={}",id,e.getClass().getSimpleName());
                    db.failed(id,"旧索引清理失败，等待重试");
                    throw new IllegalStateException("旧索引清理失败",e);
                }
            } finally { locks.unlock(id); }
        }
    }
}
