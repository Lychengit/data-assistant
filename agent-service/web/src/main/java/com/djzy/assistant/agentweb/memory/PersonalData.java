package com.djzy.assistant.agentweb.memory;

import com.djzy.assistant.agentweb.session.SessionCatalog;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.persistence.JdbcPermissionRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;

/** 使用服务器认证的登录名解析当前稳定主键。目录、网页、模型工具和后台任务共用这组边界。 */
@Service
public class PersonalData {
    public record Owner(String login, long id, Set<SystemFeature> permissions, MemoryMapper.Settings settings) {
        boolean can(SystemFeature feature) { return permissions.contains(feature); }
        boolean memory() { return can(SystemFeature.USER_MEMORY) && settings.enabled(); }
        boolean learning() { return memory() && settings.learn(); }
        boolean skills() { return can(SystemFeature.PERSONAL_SKILL); }
        void require(SystemFeature feature) { if (!can(feature)) throw ApiException.forbidden(); }
    }
    public record Source(String sessionId, String turnId) {}
    public record Item(String id, String kind, String title, String content, String scope, boolean enabled,
                       boolean pinned, long revision, String updatedAt, List<Source> sources, String skillCode,
                       String description, List<String> whenToUse, List<String> whenNotToUse,
                       List<String> examples, List<String> endpointCodes) {}
    public record Page(List<Item> items, boolean hasMore) {}
    public record Selected(String skillCode, String name) {}
    public record State(Set<SystemFeature> features, boolean memoryEnabled, boolean autoLearn,
                        boolean temporary, Selected usedSkill) {}

    final MemoryMapper db;
    final SessionCatalog sessions;
    final AuthorizationService authorization;
    final ObjectMapper json;

    public PersonalData(MemoryMapper db, SessionCatalog sessions, DataSource source, ObjectMapper json) {
        this.db = db;
        this.sessions = sessions;
        this.authorization = new AuthorizationService(new JdbcPermissionRepository(source));
        this.json = json;
    }

    Owner owner(String login) {
        Long id = db.owner(login);
        if (id == null) throw ApiException.forbidden();
        var settings = db.settings(id);
        if (settings == null) {
            db.init(id);
            settings = db.settings(id);
        }
        return new Owner(login, id, authorization.features(login), settings);
    }

    // 与用户的清空、遗忘、停用串行化。只允许在短事务内调用。
    Owner lock(Owner expected) {
        var settings = db.lock(expected.id());
        if (settings == null || !Long.valueOf(expected.id()).equals(db.owner(expected.login())))
            throw ApiException.forbidden();
        return new Owner(expected.login(), expected.id(), authorization.features(expected.login()), settings);
    }

    MemoryMapper.SessionInfo session(Owner user, String sid) {
        if (sid == null || sid.isBlank() || !sessions.exists(user.login(), sid)) throw ApiException.notFound();
        var info = db.session(user.id(), sid);
        return info == null ? new MemoryMapper.SessionInfo(false, null, null) : info;
    }

    State state(String login, String sid) {
        var user = owner(login);
        var info = sid == null || sid.isBlank() ? null : session(user, sid);
        Selected used = null;
        if (info != null && info.usedSkill() != null && user.skills()) {
            Item skill = decode(db.item(user.id(), info.usedSkill(), true));
            if (skill != null && skill.enabled()) used = new Selected(skill.skillCode(), skill.title());
        }
        return new State(user.permissions(), user.memory(), user.learning(), info != null && info.temporary(), used);
    }

    boolean allowCross(Owner user, String current) {
        return user.memory() && !session(user, current).temporary();
    }

    Source source(Owner user, String sid) {
        var info = session(user, sid);
        if (info.turnId() == null) throw ApiException.conflict("请在当前聊天重新提交");
        return new Source(sid, info.turnId());
    }

    Page list(Owner user, String kind, String query, int offset, int limit, boolean activeOnly) {
        if (!List.of("skill","work","preference","suggestion").contains(kind) || offset < 0 || limit < 1
                || limit > 100 || (query != null && query.length() > 512))
            throw ApiException.badRequest("请检查类型、关键词或分页范围");
        user.require("skill".equals(kind) ? SystemFeature.PERSONAL_SKILL : SystemFeature.USER_MEMORY);
        if (activeOnly && !"skill".equals(kind) && (!user.memory() || "suggestion".equals(kind)))
            throw ApiException.forbidden();
        var rows = db.items(user.id(), kind, query == null ? "" : query.strip(), offset, limit + 1, activeOnly);
        return new Page(rows.stream().limit(limit).map(this::decode).toList(), rows.size() > limit);
    }

    Item find(Owner user, String id, boolean skill, Long revision) {
        user.require(skill ? SystemFeature.PERSONAL_SKILL : SystemFeature.USER_MEMORY);
        if (id == null || id.isBlank()) throw ApiException.badRequest("先查询列表，提供记录编号和版本");
        Item old = decode(db.item(user.id(), id, skill));
        if (old == null) throw ApiException.notFound();
        if (revision != null && old.revision() != revision) throw conflict();
        return old;
    }

    static ApiException conflict() { return ApiException.conflict("记录已发生变化，请重新读取后再操作"); }

    Item decode(String row) {
        if (row == null) return null;
        try { return json.readValue(row, Item.class); }
        catch (JsonProcessingException e) { throw new IllegalStateException("个人记录格式错误"); }
    }

    List<Source> decodeSources(String sources) {
        try { return json.readValue(sources, new com.fasterxml.jackson.core.type.TypeReference<List<Source>>() {}); }
        catch (JsonProcessingException e) { throw new IllegalStateException("记忆来源格式错误"); }
    }

    String encode(Object data) {
        try { return json.writeValueAsString(data); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("个人记录无法序列化"); }
    }
}
