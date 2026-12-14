package com.djzy.assistant.agentweb.memory;

import static com.djzy.assistant.agentweb.memory.PersonalData.*;
import static com.djzy.assistant.common.api.SystemFeature.*;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.endpoint.AgentField;
import com.djzy.assistant.common.persistence.JdbcApiRegistry;
import jakarta.validation.constraints.NotBlank;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 交互技能和本人页面调用相同的写入逻辑。模型提出修改，范围、依赖、来源和版本由程序复核。 */
@Service
public class PersonalCommands {
    public record Target(@NotBlank String id, long revision) {}
    public record Change(
        @AgentField(description="ADD 新增、UPDATE 修改、MERGE 合并、DELETE 忘记、NO_CHANGE 不变") @NotBlank String action,
        @AgentField(description="修改或删除时传本人列表的 id") String id,
        @AgentField(description="修改或删除时传读取的 revision") Long revision,
        @AgentField(description="合并时提供全部同范围条目，第一条为保留记录") @jakarta.validation.Valid List<Target> targets,
        @AgentField(description="记忆短标题") String title,
        @AgentField(description="本次保存的完整偏好，临时要求不保存") String content,
        @AgentField(description="适用场景，global 表示通用") String scope) {}
    public record SaveSkill(
        @AgentField(description="新建省略，编辑时提供本人技能记录 id") String id,
        @AgentField(description="编辑必传原 revision") Long revision,
        @AgentField(description="个人技能名称") String name,
        @AgentField(description="一句话说明用途") String description,
        @AgentField(description="完整执行步骤、参数、检查、异常和输出规则。仅保存用户认可的规则，不含凭据或可执行脚本") String content,
        @AgentField(description="适用场景列表") List<String> whenToUse,
        @AgentField(description="只写本人明确排除的场景，没有就传空列表。同一技能可用于正常聊天和定时执行，不要自行添加限制") List<String> whenNotToUse,
        @AgentField(description="示例话术") List<String> examples,
        @AgentField(description="从可用业务接口中选择所需编码，不授予新权限") List<String> endpointCodes,
        @AgentField(description="新建默认启用。停用时只传 id、revision 和 enabled=false") Boolean enabled) {}
    public record Result(String action, String id, long revision, String name, String skillCode) {}

    private final PersonalData data;
    private final MemoryMapper db;
    private final JdbcApiRegistry apis;
    public PersonalCommands(PersonalData data, DataSource source) {
        this.data=data;
        this.db=data.db;
        this.apis=new JdbcApiRegistry(source);
    }

    @Transactional
    public void settings(Owner initial, boolean enabled, boolean learn) {
        var user = data.lock(initial);
        user.require(USER_MEMORY);
        db.setSettings(user.id(),enabled,enabled && learn);
        if (!enabled || !learn) stopLearning(user.id(),null);
    }

    @Transactional
    public void temporary(Owner initial, String sid, boolean temporary) {
        var user = data.lock(initial);
        user.require(USER_MEMORY);
        data.session(user,sid);
        db.temporary(user.id(),sid,temporary);
        if (temporary) stopLearning(user.id(),sid);
    }

    private void stopLearning(long uid, String sid) {
        db.cancelLearning(uid,sid);
        db.dropJobs(uid,sid);
    }

    @Transactional
    public Result change(Owner initial, String sid, Change action) {
        var user = data.lock(initial);
        user.require(USER_MEMORY);
        var source = data.source(user,sid);
        if ("NO_CHANGE".equals(action.action())) return new Result("NO_CHANGE",null,0,null,null);
        if ("DELETE".equals(action.action())) {
            Item old = checked(user,action.id(),action.revision(),false);
            forget(user,old,source);
            return new Result("DELETE",old.id(),old.revision(),old.title(),null);
        }
        if (!user.memory() || data.session(user,sid).temporary()) throw ApiException.badRequest("此会话未启用记忆保存");
        String text = required(action.content(),4000);
        String scope = optional(action.scope(),160);
        String title = optional(action.title(),160);
        switch (action.action()) {
            case "ADD" -> {
                if (action.id()!=null || action.revision()!=null) throw ApiException.badRequest("新增偏好时请省略编号和版本");
                String id = id();
                check(db.newEntry(user.id(),id,"preference",title.isBlank()?shortTitle(text):title,text,
                        scope.isBlank()?"global":scope,data.encode(List.of(source)),null));
                db.invalidate(user.id(),false);
                return result("ADD",data.find(user,id,false,null));
            }
            case "UPDATE", "MERGE" -> {
                List<Target> targets = action.targets();
                if ("UPDATE".equals(action.action())) {
                    if (action.revision()==null) throw conflict();
                    targets=List.of(new Target(action.id(),action.revision()));
                } else if (targets==null || targets.size()<2 || targets.size()>100) {
                    throw ApiException.badRequest("请明确要合并的同类记忆和原版本");
                }
                var seen = new LinkedHashSet<String>();
                var sources = new LinkedHashSet<Source>();
                Item first = null;
                for (Target target: targets) {
                    if (target==null || !seen.add(target.id())) throw ApiException.badRequest("合并目标无效或重复");
                    Item old = checked(user,target.id(),target.revision(),false);
                    if (!old.kind().equals("preference") || (first!=null && !old.scope().equals(first.scope())))
                        throw ApiException.badRequest("只能合并相同范围的偏好");
                    if (first==null) first=old;
                    else check(db.delete(user.id(),old.id(),old.revision(),false));
                    sources.addAll(old.sources());
                }
                sources.add(source);
                if (first==null) throw conflict();
                if (targets.size()>1 && !scope.isBlank() && !first.scope().equals(scope))
                    throw ApiException.badRequest("合并不能改变适用范围");
                check(db.updateEntry(user.id(),first.id(),first.revision(),first.kind(),title.isBlank()?first.title():title,
                        text,scope.isBlank()?first.scope():scope,first.enabled(),false,data.encode(sources),null));
                sources.remove(source);
                invalidatePast(user,List.copyOf(sources));
                return result(action.action(),data.find(user,first.id(),false,null));
            }
            default -> throw ApiException.badRequest("记忆操作类型无效");
        }
    }

    @Transactional
    public Result saveSkill(Owner initial, String sid, SaveSkill input) {
        var user=data.lock(initial);
        user.require(PERSONAL_SKILL);
        Item old=input.id()==null?null:checked(user,input.id(),input.revision(),true);
        var sources=new LinkedHashSet<Source>();
        if (old!=null) sources.addAll(old.sources());
        if (sid!=null) sources.add(data.source(user,sid));
        String name=required(coalesce(input.name(),old==null?null:old.title()),128);
        String description=required(coalesce(input.description(),old==null?null:old.description()),2000);
        String content=required(coalesce(input.content(),old==null?null:old.content()),20000);
        List<String> use=lines(input.whenToUse(),old==null?List.of():old.whenToUse());
        List<String> avoid=lines(input.whenNotToUse(),old==null?List.of():old.whenNotToUse());
        List<String> examples=lines(input.examples(),old==null?List.of():old.examples());
        List<String> endpoints=lines(input.endpointCodes(),old==null?List.of():old.endpointCodes());
        boolean enabled=input.enabled()==null ? old==null || old.enabled() : input.enabled();
        if (enabled || old==null || !old.endpointCodes().equals(endpoints)) checkDependencies(user,endpoints);
        String id=old==null?id():old.id();
        try {
            if (old==null) {
                if (!enabled || input.revision()!=null) throw ApiException.badRequest("新建技能默认启用，请省略版本");
                check(db.newSkill(user.id(),id,"personal_"+id.replace("-",""),name,description,content,
                        data.encode(use),data.encode(avoid),data.encode(examples),data.encode(endpoints),data.encode(sources)));
            } else {
                check(db.updateSkill(user.id(),id,old.revision(),name,description,content,data.encode(use),data.encode(avoid),
                        data.encode(examples),data.encode(endpoints),enabled,data.encode(sources)));
                if (!enabled) db.removeUsedSkill(user.id(),old.skillCode());
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("你已有同名技能，请更名或明确选择要更新的技能");
        }
        return result(old==null?"CREATE":"UPDATE",data.find(user,id,true,null));
    }

    // 个人定义不会增加接口绑定。被撤权的依赖不能继续执行，业务调用仍经过网关。
    public void checkDependencies(Owner user, List<String> endpoints) {
        if (endpoints.isEmpty()) return;
        Set<Long> allowed=data.authorization.apiSet(user.login());
        for (String code:endpoints) {
            var api=apis.findByCode(code).orElseThrow(() -> ApiException.badRequest("请从当前可用目录选择接口编码"));
            if (!api.enabled() || !allowed.contains(api.id()) || code.startsWith("scheduled-task.")
                    || code.startsWith("user-memory.") || code.startsWith("personal-skill."))
                throw ApiException.badRequest("技能依赖不可用，请检查权限和接口状态");
        }
    }

    @Transactional
    public void edit(Owner initial, String id, Item submitted) {
        var user=data.lock(initial);
        if ("skill".equals(submitted.kind())) {
            saveSkill(user,null,new SaveSkill(id,submitted.revision(),submitted.title(),submitted.description(),submitted.content(),
                    submitted.whenToUse(),submitted.whenNotToUse(),submitted.examples(),submitted.endpointCodes(),submitted.enabled()));
            return;
        }
        Item old=checked(user,id,submitted.revision(),false);
        if (!old.kind().equals(submitted.kind()) || old.kind().equals("suggestion"))
            throw ApiException.badRequest("建议请先采纳或忽略");
        String title=required(submitted.title(),160);
        String content=required(submitted.content(),4000);
        String scope=optional(submitted.scope(),160);
        boolean changed=!title.equals(old.title()) || !content.equals(old.content()) || !scope.equals(old.scope());
        check(db.updateEntry(user.id(),id,old.revision(),old.kind(),title,content,scope,submitted.enabled(),
                old.kind().equals("work") && submitted.pinned(),data.encode(old.sources()),changed?System.currentTimeMillis():null));
        if (changed && old.kind().equals("preference")) invalidatePast(user,old.sources());
        else db.invalidate(user.id(),false);
    }

    @Transactional
    public void accept(Owner initial, String id, long revision) {
        Owner user=data.lock(initial);
        Item item=checked(user,id,revision,false);
        if (!item.kind().equals("suggestion") || List.of("skill","conflict").contains(item.scope()))
            throw ApiException.badRequest("仅可直接采纳偏好建议，技能请在对话中创建");
        check(db.updateEntry(user.id(),id,revision,"preference",item.title(),item.content(),item.scope(),true,false,
                data.encode(item.sources()),null));
        db.invalidate(user.id(),false);
    }

    @Transactional
    public void delete(Owner initial, String id, long revision, boolean skill, String sid) {
        Owner user=data.lock(initial);
        Item old=checked(user,id,revision,skill);
        forget(user,old,sid==null?null:data.source(user,sid));
    }

    @Transactional
    public void deleteItem(Owner initial, String id, long revision) {
        var user=data.lock(initial);
        delete(user,id,revision,user.skills() && db.item(user.id(),id,true)!=null,null);
    }

    private void forget(Owner user, Item item, Source request) {
        boolean skill="skill".equals(item.kind());
        check(db.delete(user.id(),item.id(),item.revision(),skill));
        if (skill) {
            db.removeUsedSkill(user.id(),item.skillCode());
        } else {
            var refs=new ArrayList<>(item.sources());
            if (request!=null) refs.add(request);
            if ("suggestion".equals(item.kind())) {
                db.dismiss(user.id(),item.scope(),item.content());
                db.invalidate(user.id(),false);
            } else invalidatePast(user,refs);
        }
    }

    // 只让撤回的来源失效，不删除原聊天，也不允许旧总结通过换一个条目编号恢复内容。
    private void invalidatePast(Owner user, List<Source> refs) {
        db.invalidate(user.id(),false);
        for (Source ref:refs) {
            db.withdraw(user.id(),ref.sessionId(),ref.turnId());
            db.dropIndex(user.id(),ref.sessionId(),ref.turnId());
        }
        if (!refs.isEmpty()) db.discardDerived(user.id(),data.encode(refs));
    }

    @Transactional
    public void clear(Owner initial, boolean skill) {
        Owner user=data.lock(initial);
        // 即便角色已经撤权，本人仍可主动清除自己的数据。
        db.clear(user.id(),skill);
        if (skill) db.removeUsedSkill(user.id(),null);
        else {
            db.invalidate(user.id(),true);
            db.clearDismissals(user.id());
            stopLearning(user.id(),null);
            db.dropIndex(user.id(),null,null);
        }
    }

    private Item checked(Owner user,String id,Long revision,boolean skill) {
        if (revision==null || revision<1) throw conflict();
        return data.find(user,id,skill,revision);
    }
    private static Result result(String action, Item item) {
        return new Result(action,item.id(),item.revision(),item.title(),item.skillCode());
    }
    private static void check(int count) { if (count!=1) throw conflict(); }
    private static String id() { return UUID.randomUUID().toString(); }
    private static String shortTitle(String text) { return text.substring(0,text.offsetByCodePoints(0,Math.min(32,text.codePointCount(0,text.length())))); }
    private static String coalesce(String value,String original) { return value==null?original:value; }
    static String required(String value,int max) {
        if (value==null || value.isBlank()) throw ApiException.badRequest("请提供完整的名称、说明和内容");
        return optional(value,max);
    }
    static String optional(String value,int max) {
        if (value==null) return "";
        if (value.length()>max || value.indexOf(0)>=0) throw ApiException.badRequest("内容格式或长度超出限制");
        return value.strip();
    }
    private static List<String> lines(List<String> values,List<String> original) {
        if (values==null) return original;
        if (values.size()>100) throw ApiException.badRequest("列表过长");
        return values.stream().map(s->required(s,1200)).distinct().toList();
    }
}
