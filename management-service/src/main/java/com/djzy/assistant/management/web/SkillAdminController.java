package com.djzy.assistant.management.web;

import com.djzy.assistant.common.identity.UserIdentity;
import com.djzy.assistant.management.repo.SkillRepository;
import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.SkillAdminService;
import com.djzy.assistant.management.service.SkillLifecycle;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpHeaders;
import org.springframework.web.bind.annotation.*;

/** 已发布技能清单、接口绑定查询与启停；内容与绑定由草稿发布管理。 */
@RestController
@RequestMapping("/v1/admin/skill")
public class SkillAdminController {
    private final SkillAdminService skills;
    private final CurrentUserService users;
    private final SkillLifecycle lifecycle;

    public SkillAdminController(SkillAdminService skills, CurrentUserService users, SkillLifecycle lifecycle) {
        this.skills = skills;
        this.users = users;
        this.lifecycle = lifecycle;
    }

    @GetMapping
    public List<SkillRepository.SkillSummary> list(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        users.requireAdmin(auth);
        return skills.listSkills().stream().filter(SkillRepository.SkillSummary::databaseSkill).toList();
    }

    @GetMapping("/{code}")
    public Map<String, Object> detail(@PathVariable String code, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        users.requireAdmin(auth);
        if (skills.listSkills().stream().noneMatch(s -> s.databaseSkill() && s.skillCode().equals(code)))
            throw new IllegalArgumentException("技能不存在");
        return Map.of("boundEndpointCodes", skills.listBoundEndpointCodes(code));
    }

    public record EnabledRequest(Boolean enabled) {}
    public record LifecycleRequest(String action, long revision) {}
    @GetMapping("/{code}/workspace")
    public SkillLifecycle.Detail workspace(@PathVariable String code, @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        users.requireAdmin(auth);
        return lifecycle.detail(code);
    }
    @PutMapping("/{code}/lifecycle")
    public Map<String,Boolean> change(@PathVariable String code, @RequestBody LifecycleRequest input,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        lifecycle.change(code,input.revision(),input.action(),users.requireAdmin(auth).userId());
        return Map.of("updated",true);
    }

    @PutMapping("/{code}/enabled")
    public Map<String, Object> setEnabled(@PathVariable String code, @RequestBody EnabledRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        UserIdentity admin = users.requireAdmin(auth);
        if (request == null || request.enabled() == null) throw new IllegalArgumentException("缺少技能状态");
        if (skills.listSkills().stream().noneMatch(s -> s.databaseSkill() && s.skillCode().equals(code)))
            throw new IllegalArgumentException("技能不存在");
        boolean updated = skills.setEnabled(code, request.enabled(), admin.userId(), null);
        return Map.of("skillCode", code, "enabled", request.enabled(), "updated", updated);
    }
}
