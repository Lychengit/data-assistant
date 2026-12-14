package com.djzy.assistant.agentweb.memory;

import static com.djzy.assistant.common.api.SystemFeature.*;
import com.djzy.assistant.agentweb.memory.PersonalCommands.*;
import com.djzy.assistant.agentweb.memory.PersonalData.Page;
import com.djzy.assistant.agentweb.scheduled.AgentEndpointsEnabled;
import com.djzy.assistant.agentweb.scheduled.InteractiveFeatureGuard;
import com.djzy.assistant.agentweb.web.ApiException;
import com.djzy.assistant.common.api.ApiEnvelope;
import com.djzy.assistant.common.api.ApiKind;
import com.djzy.assistant.common.api.ConfirmationPolicy;
import com.djzy.assistant.common.endpoint.AgentEndpoint;
import com.djzy.assistant.common.endpoint.AgentField;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Conditional;
import org.springframework.web.bind.annotation.*;

/** 模型的管理操作必须经由网关签名并携带内置技能、交互会话。定时执行没有这些入口。 */
@RestController
@Conditional(AgentEndpointsEnabled.class)
public class PersonalEndpoints {
    public record ListArgs(
            @AgentField(description="记忆类型 preference、work、suggestion，默认 preference。查询个人技能时忽略") String kind,
            @AgentField(description="可选关键词，留空列出全部") String q,
            @AgentField(description="分页起点，默认从零开始") Integer offset,
            @AgentField(description="每页 1 到 100 条，默认 10") Integer limit) {}

    private final InteractiveFeatureGuard guard;
    private final PersonalData data;
    private final PersonalCommands commands;
    public PersonalEndpoints(InteractiveFeatureGuard guard, PersonalData data, PersonalCommands commands) {
        this.guard=guard;
        this.data=data;
        this.commands=commands;
    }

    @PostMapping("/user-memory/list")
    @AgentEndpoint(code="user-memory.list",name="查看我的记忆",summary="列出本人偏好、工作记录或待采纳建议。先读取 id、revision 再操作，建议不能作为已生效的偏好。",
            sideEffect=ApiKind.READ)
    public Page memories(@Valid @RequestBody ApiEnvelope<ListArgs> request) {
        var caller=guard.require(request,USER_MEMORY);
        var user=data.owner(caller.userId());
        if (!data.allowCross(user,caller.interactiveSessionId())) throw ApiException.forbidden();
        String kind=request.args().kind();
        if ("skill".equals(kind)) throw ApiException.forbidden();
        return page(user,kind==null?"preference":kind,request.args());
    }

    @PostMapping("/user-memory/change")
    @AgentEndpoint(code="user-memory.change",name="更新我的记忆",summary="仅根据本人明确要求新增、纠正、合并或忘记偏好。先核实已有内容，临时例外不改变长期偏好。",
            sideEffect=ApiKind.WRITE,confirmation=ConfirmationPolicy.NONE)
    public Result change(@Valid @RequestBody ApiEnvelope<Change> request) {
        var caller=guard.require(request,USER_MEMORY);
        var user=data.owner(caller.userId());
        if (data.session(user,caller.interactiveSessionId()).temporary()) throw ApiException.forbidden();
        return commands.change(user,caller.interactiveSessionId(),request.args());
    }

    @PostMapping("/personal-skills/list")
    @AgentEndpoint(code="personal-skill.list",name="查看我的个人技能",summary="查询本人个人技能，包括已停用项。管理时先取 id 和 revision，使用时用 skillCode 读取 skill_details。",
            sideEffect=ApiKind.READ)
    public Page skills(@Valid @RequestBody ApiEnvelope<ListArgs> request) {
        var caller=guard.require(request,PERSONAL_SKILL);
        return page(data.owner(caller.userId()),"skill",request.args());
    }

    @PostMapping("/personal-skills/save")
    @AgentEndpoint(code="personal-skill.save",name="保存我的个人技能",summary="用户明确要求时，将认可的工作步骤保存并启用。新建传 name、description、content。编辑或启停传 id、revision 和变更字段。技能不授予业务权限。",
            sideEffect=ApiKind.WRITE,confirmation=ConfirmationPolicy.NONE)
    public Result save(@Valid @RequestBody ApiEnvelope<SaveSkill> request) {
        var caller=guard.require(request,PERSONAL_SKILL);
        return commands.saveSkill(data.owner(caller.userId()),caller.interactiveSessionId(),request.args());
    }

    @PostMapping("/personal-skills/delete")
    @AgentEndpoint(code="personal-skill.delete",name="删除我的个人技能",summary="仅删除本人明确指定的个人技能。使用列表返回的 id 和 revision。",
            sideEffect=ApiKind.WRITE,confirmation=ConfirmationPolicy.NONE)
    public Result delete(@Valid @RequestBody ApiEnvelope<Target> request) {
        var caller=guard.require(request,PERSONAL_SKILL);
        Target t=request.args();
        commands.delete(data.owner(caller.userId()),t.id(),t.revision(),true,caller.interactiveSessionId());
        return new Result("DELETE",t.id(),t.revision(),null,null);
    }

    private Page page(PersonalData.Owner user, String kind, ListArgs args) {
        return data.list(user,kind,args.q(),args.offset()==null?0:args.offset(),args.limit()==null?10:args.limit(),false);
    }
}
