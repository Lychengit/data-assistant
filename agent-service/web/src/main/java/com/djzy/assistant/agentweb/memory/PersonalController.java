package com.djzy.assistant.agentweb.memory;

import com.djzy.assistant.agentweb.memory.PersonalData.*;
import com.djzy.assistant.common.web.auth.CurrentUser;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/** 本人管理页面只接收操作对象，从登录态获取用户身份。 */
@RestController
@RequestMapping("/v1/agent/personal")
public class PersonalController {
    public record Settings(boolean memoryEnabled, boolean autoLearn) {}
    public record Temporary(String sessionId, boolean temporary) {}
    private static final Map<String, Boolean> OK=Map.of("ok",true);
    private final PersonalData data;
    private final PersonalCommands commands;

    public PersonalController(PersonalData data, PersonalCommands commands) {
        this.data=data;
        this.commands=commands;
    }

    @GetMapping("/state")
    public State state(@CurrentUser String user, @RequestParam(required=false) String sessionId) {
        return data.state(user,sessionId);
    }

    @PutMapping("/settings")
    public Map<String,Boolean> settings(@CurrentUser String user, @RequestBody Settings input) {
        commands.settings(data.owner(user),input.memoryEnabled(),input.autoLearn());
        return OK;
    }

    @PutMapping("/temporary")
    public Map<String,Boolean> temporary(@CurrentUser String user,@RequestBody Temporary input) {
        commands.temporary(data.owner(user),input.sessionId(),input.temporary());
        return OK;
    }

    @GetMapping("/items")
    public Page items(@CurrentUser String user,@RequestParam String kind,@RequestParam(defaultValue="") String q,
                      @RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="30") int limit) {
        return data.list(data.owner(user),kind,q,offset,limit,false);
    }

    @PutMapping("/items/{id}")
    public Map<String,Boolean> edit(@CurrentUser String user,@PathVariable String id,@RequestBody Item item) {
        commands.edit(data.owner(user),id,item);
        return OK;
    }

    @DeleteMapping("/items/{id}")
    public Map<String,Boolean> delete(@CurrentUser String user,@PathVariable String id,@RequestParam long revision) {
        commands.deleteItem(data.owner(user),id,revision);
        return OK;
    }

    @PostMapping("/items/{id}/accept")
    public Map<String,Boolean> accept(@CurrentUser String user,@PathVariable String id,@RequestParam long revision) {
        commands.accept(data.owner(user),id,revision);
        return OK;
    }

    @DeleteMapping("/memories")
    public Map<String,Boolean> clear(@CurrentUser String user) {
        commands.clear(data.owner(user),false);
        return OK;
    }

    @DeleteMapping("/skills")
    public Map<String,Boolean> clearSkills(@CurrentUser String user) {
        commands.clear(data.owner(user),true);
        return OK;
    }
}
