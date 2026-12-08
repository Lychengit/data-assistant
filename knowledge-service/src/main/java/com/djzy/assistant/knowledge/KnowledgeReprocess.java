package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import java.util.Set;
import java.util.UUID;
import org.apache.ibatis.session.SqlSessionFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** Explicit, resumable preparation; existing indexing workers perform the subsequent work. */
@Service
public class KnowledgeReprocess {
    public static class Busy extends RuntimeException {
        public Busy() { super("资料正在处理或状态不允许重新处理，请稍后再试"); }
    }
    private static final Logger log=LoggerFactory.getLogger(KnowledgeReprocess.class);
    private final SqlSessionFactory sessions;
    private final KnowledgeIndexCleanup indexes;
    private final ObjectStorage storage;
    public KnowledgeReprocess(SqlSessionFactory sessions,KnowledgeIndexCleanup indexes,ObjectStorage storage) {
        this.sessions=sessions; this.indexes=indexes; this.storage=storage;
    }

    public void prepare(String library,UUID id,String kind) {
        if(library==null || library.isBlank() || id==null || kind==null || !Set.of("full","relation","document").contains(kind))
            throw new IllegalArgumentException("重新处理参数无效");
        try(var session=sessions.openSession(true)) {
            var lock=session.getMapper(KnowledgeDeletionMapper.class);
            var db=session.getMapper(KnowledgeReprocessMapper.class);
            if(!lock.tryLock(id)) throw new Busy();
            try {
                var doc=db.get(library,id);
                if(doc==null) throw new IllegalArgumentException("资料不存在或不是当前版本");
                boolean xmind="xmind".equals(doc.get("content_format"));
                boolean full="full".equals(kind);
                boolean relation=full || "relation".equals(kind);
                boolean document=full || "document".equals(kind);
                String state=String.valueOf(doc.get("reprocess_state"));
                if("idle".equals(state)) {
                    if(doc.get("content_format")==null || (!full &&
                        !Boolean.TRUE.equals(doc.get(relation ? "relation_enabled" : "document_enabled"))))
                        throw new IllegalArgumentException("该资料或知识库不支持所选处理方式");
                    if(!full && xmind && !"parsed".equals(doc.get("status"))) throw new IllegalArgumentException("请先完成资料解析");
                    if(db.begin(library,id,kind)!=1) throw new Busy();
                } else if(db.resume(library,id,kind)!=1) throw new Busy();
                // A prior indexing transaction may have committed while the state update waited.
                doc=db.get(library,id);
                try {
                    if(!Boolean.TRUE.equals(doc.get("reprocess_relation_done"))) {
                        if(relation && KnowledgeIndexCleanup.hasRelation(doc)) indexes.removeRelation(library,id);
                        if(db.relationDone(id)!=1) throw new IllegalStateException("无法记录关系索引清理状态");
                    }
                    if(!Boolean.TRUE.equals(doc.get("reprocess_page_done"))) {
                        if(document && KnowledgeIndexCleanup.hasPage(doc)) {
                            String pageId=(String)doc.get("pageindex_id");
                            if(pageId==null) {
                                pageId=indexes.findPageId(library,id);
                                if(pageId!=null && db.setPageId(id,pageId)!=1) throw new IllegalStateException("无法记录文档索引标识");
                            }
                            if(pageId!=null) indexes.removePage(library,id,pageId);
                        }
                        if(db.pageDone(id)!=1) throw new IllegalStateException("无法记录文档索引清理状态");
                    }
                    if(!Boolean.TRUE.equals(doc.get("reprocess_parsed_done"))) {
                        if(xmind && full) {
                            String parsed=(String)doc.get("parsed_storage_key");
                            if(parsed!=null) storage.delete(parsed);
                        }
                        if(db.parsedDone(id)!=1) throw new IllegalStateException("无法记录解析产物清理状态");
                    }
                    int finished=xmind && full ? db.finishAndEnqueueParse(id) : db.finish(id);
                    if(finished!=1) throw new IllegalStateException("无法提交重新处理");
                } catch(Exception e) {
                    log.warn("资料重新处理准备失败 documentId={} type={}",id,e.getClass().getSimpleName());
                    db.fail(id,"重新处理准备未完成，请检查索引服务及存储后重试");
                    throw new IllegalStateException("重新处理未完成，可查看状态后重试",e);
                }
            } finally { lock.unlock(id); }
        }
    }
}
