package com.djzy.assistant.agentweb.memory;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 所有私人数据的读写都以从登录账号解析出的 sys_user.id 限定范围。 */
@Mapper
public interface MemoryMapper {
    record Settings(boolean enabled, boolean learn, long revision, long clearedAt) {}
    record SessionInfo(boolean temporary, String turnId, String usedSkill) {}
    record Candidate(String id, String kind, String name, String summary, String scope, String skillCode, String sources) {}
    record SearchHit(String sessionId, String turnId, String messageId, String role, String excerpt, long atMs) {}
    record Job(long owner, String username, String session, String claim, int attempts,
               String partialTurn, String partialHash, int partialOffset, String partialNotes) {}
    record Input(String turnId, String text, long atMs) {}
    record Previous(String sessionId,String turnId,String text) {}

    Long owner(@Param("username") String username);
    int init(long uid);
    Settings settings(long uid);
    Settings lock(long uid);
    int setSettings(long uid, boolean enabled, boolean learn);
    int invalidate(long uid, boolean clear);
    SessionInfo session(long uid, String sid);
    int temporary(long uid, String sid, boolean value);
    int beginSession(long uid, String sid, String turn);
    int useSkill(long uid, String sid, String turn, String code);
    int rememberSize(long uid, String sid, String turn, int chars);
    int recentSize(long uid, String sid);
    int beginTurn(long uid, String sid, String turn, boolean privateTurn, boolean learn);
    int finishTurn(long uid, String sid, String turn, boolean success);
    boolean privateTurn(long uid, String sid, String turn);
    List<String> excluded(long uid, String sid, boolean cross);
    int withdraw(long uid, String sid, String turn);
    int discardDerived(long uid, String sources);
    int dropIndex(long uid, String sid, String turn);
    List<String> items(long uid, String kind, String q, int offset, int limit, boolean active);
    String item(long uid, String id, boolean skill);
    List<Candidate> candidates(long uid, String kind, String q, int offset, int limit);
    int newEntry(long uid, String id, String kind, String title, String content, String scope, String sources, Long activity);
    int updateEntry(long uid, String id, long revision, String kind, String title, String content,
                    String scope, boolean enabled, boolean pinned, String sources, Long activity);
    int newSkill(long uid, String id, String code, String name, String description, String content,
                 String use, String avoid, String examples, String endpoints, String sources);
    int updateSkill(long uid, String id, long revision, String name, String description, String content,
                    String use, String avoid, String examples, String endpoints, boolean enabled, String sources);
    int delete(long uid, String id, long revision, boolean skill);
    int clear(long uid, boolean skill);
    int dismiss(long uid, String scope, String content);
    int clearDismissals(long uid);
    int removeUsedSkill(long uid, String code);
    List<String> staleSessions(long uid, List<com.djzy.assistant.agentweb.session.SessionSummary> sessions);
    int index(long uid, String sid, List<com.djzy.assistant.agentweb.session.SessionTranscript.VisibleMessage> messages);
    int watermark(long uid, String sid, long stamp);
    List<SearchHit> search(long uid, String sid, List<String> words, boolean any, int offset, int limit);
    int defer(long uid, String sid, int delay);
    int enqueue(long uid, String sid, int delay);
    int skipLearning(long uid, String sid, String turn);
    int cancelLearning(long uid, String sid);
    int dropJobs(long uid, String sid);
    Job claim(String claim, int lease, int calls);
    List<Input> pending(long uid, String sid);
    List<String> relatedWork(long uid,String sid,String query);
    List<Previous> priorInputs(long uid,String query);
    boolean awaiting(long uid,String sid);
    boolean occupied(long uid,String sid);
    int consolidate();
    boolean owns(Job job);
    int savePartial(Job job, String turn, String hash, int offset, String notes);
    int markDone(long uid, String sid, List<String> ids);
    int release(Job job, Integer retrySeconds, String failure, int calls);
    LocalDate reserve(long uid, int tokens, int daily, int calls);
    int account(long uid, LocalDate day, int difference);
    int expire();
}
