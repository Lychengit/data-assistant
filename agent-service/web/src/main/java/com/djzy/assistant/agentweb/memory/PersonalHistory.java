package com.djzy.assistant.agentweb.memory;

import static com.djzy.assistant.agentweb.memory.PersonalData.Owner;
import com.djzy.assistant.agentweb.session.SessionSummary;
import com.djzy.assistant.agentweb.session.SessionTranscript.VisibleMessage;
import com.djzy.assistant.agentweb.web.ApiException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 搜索索引只提供线索。正文、摘要引用和权限都以当前用户实际可见的原生日志为准。 */
@Service
public class PersonalHistory {
    private final PersonalData data;
    private final MemoryMapper db;

    public PersonalHistory(PersonalData data) {
        this.data=data;
        this.db=data.db;
    }

    private List<VisibleMessage> read(Owner owner, String sid, boolean cross) {
        data.session(owner,sid);
        Set<String> excluded=new HashSet<>(db.excluded(owner.id(),sid,cross));
        long cutoff=owner.settings().clearedAt();
        return data.sessions.visibleMessages(owner.login(),sid).stream()
                .filter(m->m.messageId()!=null && m.turnId()!=null && m.text()!=null && !m.text().isBlank())
                .filter(m->"user".equals(m.role()) || "assistant".equals(m.role()))
                .filter(m->!excluded.contains(m.turnId()))
                .filter(m->!cross || cutoff==0 || m.atMs()!=null && m.atMs()>cutoff)
                .toList();
    }

    /** 只在搜索未追平的会话或成功结束的新轮次上更新索引。长会话分次写入，避免一条 SQL 超过参数上限。 */
    void index(Owner user, String sid, String turn, long stamp) {
        var visible=read(user,sid,true).stream().filter(m->turn==null || turn.equals(m.turnId())).toList();
        for (int i=0;i<visible.size();i+=128)
            db.index(user.id(),sid,visible.subList(i,Math.min(i+128,visible.size())));
        if (turn==null) db.watermark(user.id(),sid,stamp);
    }

    Object search(Owner user,String current,Map<String,Object> args) {
        String requested=string(args,"sessionId","");
        boolean cross=data.allowCross(user,current);
        if (!cross && !requested.isBlank() && !current.equals(requested)) throw ApiException.forbidden();
        String scope=requested.isBlank()?(cross?null:current):requested;
        String query=PersonalCommands.required(string(args,"query",""),240);
        int offset=number(args,"offset",0,1_000_000);
        boolean any="any".equals(args.get("match"));
        List<String> words="literal".equals(args.get("match"))?List.of(query):List.of(query.split("\\s+"));
        if (words.size()>16) throw ApiException.badRequest("请缩小关键词范围");
        if (current.equals(scope)) {
            // 同一会话的临时轮次允许在原聊天读取，不进入跨聊索引。
            var matches=read(user,current,false).stream().filter(m->matches(m.text(),words,any))
                    .map(m->hit(current,m)).toList();
            int start=Math.min(matches.size(),offset),end=Math.min(matches.size(),start+12);
            return Map.of("items",matches.subList(start,end),"nextOffset",end,"hasMore",end<matches.size(),"indexComplete",true);
        }
        if (scope!=null) data.session(user,scope);
        var sessions=data.sessions.list(user.login()).stream().filter(s->scope==null || scope.equals(s.sessionId())).toList();
        boolean complete=catchUp(user,sessions);
        var hits=db.search(user.id(),scope,words,any,offset,13);
        List<Object> results=new ArrayList<>();
        Map<String,List<VisibleMessage>> checked=new LinkedHashMap<>();
        for (var h:hits.stream().limit(12).toList()) {
            if (!data.sessions.exists(user.login(),h.sessionId())) continue;
            var messages=checked.computeIfAbsent(h.sessionId(),key->read(user,key,true));
            messages.stream().filter(m->h.messageId().equals(m.messageId()) && matches(m.text(),words,any))
                    .findFirst().ifPresent(m->results.add(hit(h.sessionId(),m)));
        }
        return Map.of("items",results,"nextOffset",offset+Math.min(12,hits.size()),"hasMore",hits.size()>12,
                "indexComplete",complete,"hint",complete?"用 thread_history 核对命中消息和前后文":"索引仍在追平，结果可能不全。重复原查询继续补齐");
    }

    private boolean catchUp(Owner user,List<SessionSummary> sessions) {
        int remaining=8;
        for (int i=0;i<sessions.size();i+=256) {
            var batch=sessions.subList(i,Math.min(i+256,sessions.size()));
            var stale=new HashSet<>(db.staleSessions(user.id(),batch));
            for (var session:batch) {
                if (!stale.contains(session.sessionId())) continue;
                if (remaining--<=0) return false;
                index(user,session.sessionId(),null,session.lastActiveMs());
            }
        }
        return true;
    }

    private static boolean matches(String body,List<String> words,boolean any) {
        String folded=body.toLowerCase(java.util.Locale.ROOT);
        var keys=words.stream().map(s->s.toLowerCase(java.util.Locale.ROOT));
        return any?keys.anyMatch(folded::contains):keys.allMatch(folded::contains);
    }

    private static MemoryMapper.SearchHit hit(String sid,VisibleMessage m) {
        return new MemoryMapper.SearchHit(sid,m.turnId(),m.messageId(),m.role(),clip(m.text(),0,260),m.atMs()==null?0:m.atMs());
    }

    Object history(Owner user,String current,Map<String,Object> args) {
        String sid=string(args,"sessionId",current);
        boolean cross=!current.equals(sid);
        if (cross && !data.allowCross(user,current)) throw ApiException.forbidden();
        List<VisibleMessage> visible=read(user,sid,cross);
        String message=string(args,"messageId","");
        String turn=string(args,"turnId","");
        if (args.get("seq")!=null) {
            long sequence=number(args,"seq",0,Integer.MAX_VALUE);
            var ids=new HashSet<>(data.sessions.summarySources(user.login(),sid,sequence));
            visible=visible.stream().filter(m->ids.contains(m.messageId())).toList();
            if (visible.isEmpty()) throw ApiException.notFound();
        }
        int start=0;
        if (!message.isBlank() || !turn.isBlank()) {
            while (start<visible.size() && (!message.isBlank()?!visible.get(start).messageId().equals(message)
                    :!visible.get(start).turnId().equals(turn))) start++;
            if (start==visible.size()) throw ApiException.notFound();
            start=Math.max(0,start-number(args,"before",1,100));
        }
        int pos=number(args,"offset",start,1_000_000);
        int charOffset=number(args,"charOffset",0,Integer.MAX_VALUE);
        int budget=8000;
        var page=new ArrayList<Map<String,Object>>();
        while (pos<visible.size() && budget>=2 && page.size()<32) {
            var m=visible.get(pos);
            if (charOffset>m.text().length() || charOffset<m.text().length() && Character.isLowSurrogate(m.text().charAt(charOffset)))
                throw ApiException.badRequest("无效的原文位置");
            String text=clip(m.text(),charOffset,budget);
            var row=new LinkedHashMap<String,Object>();
            row.put("turnId",m.turnId());
            row.put("messageId",m.messageId());
            row.put("role",m.role());
            row.put("text",text);
            row.put("atMs",m.atMs());
            row.put("charOffset",charOffset);
            page.add(row);
            budget-=text.length();
            charOffset+=text.length();
            if (charOffset<m.text().length()) break;
            pos++;
            charOffset=0;
        }
        return Map.of("sessionId",sid,"messages",page,"hasMore",pos<visible.size(),"nextOffset",pos,"nextCharOffset",charOffset);
    }

    static String clip(String s,int start,int count) {
        int end=start+Math.min(count,s.length()-start);
        if (end>start && end<s.length() && Character.isHighSurrogate(s.charAt(end-1))) end--;
        return s.substring(start,end);
    }
    static int number(Map<String,Object> args,String key,int fallback,int max) {
        Object value=args.get(key);
        if (value==null) return fallback;
        if (value instanceof Number n && n.doubleValue()>=0 && n.doubleValue()<=max && n.intValue()==n.doubleValue()) return n.intValue();
        throw ApiException.badRequest("请使用返回的有效位置");
    }
    static String string(Map<String,Object> args,String key,String fallback) {
        return args.get(key) instanceof String s && !s.isBlank()?s.strip():fallback;
    }
}
