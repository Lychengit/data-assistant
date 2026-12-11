package com.djzy.assistant.management.web;

import com.djzy.assistant.management.service.CurrentUserService;
import com.djzy.assistant.management.service.SkillDraftService;
import com.djzy.assistant.management.service.SkillLifecycle;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import java.io.IOException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/** 管理员编辑草稿；接口绑定仅在发布流程完成后生效。 */
@RestController
@RequestMapping("/v1/admin/skill-drafts")
public class SkillDraftController {
    private final SkillDraftService drafts;
    private final CurrentUserService users;
    private final SkillLifecycle lifecycle;
    public SkillDraftController(SkillDraftService drafts, CurrentUserService users, SkillLifecycle lifecycle) {
        this.drafts = drafts; this.users = users; this.lifecycle = lifecycle;
    }
    @DeleteMapping("/{code}")
    public void discard(@PathVariable String code, @RequestParam long revision,
            @RequestHeader(value=HttpHeaders.AUTHORIZATION,required=false) String auth) {
        lifecycle.discardDraft(code, revision, users.requireAdmin(auth).userId());
    }
    @GetMapping
    public java.util.List<SkillDraftService.DraftSummary> list(@RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        users.requireAdmin(auth);
        return drafts.list();
    }
    @GetMapping("/{code}")
    public SkillDraftService.Draft get(@PathVariable String code, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        users.requireAdmin(auth);
        return drafts.get(code);
    }
    @PostMapping
    public SkillDraftService.Draft create(@RequestBody SkillDraftService.Input input, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        return drafts.create(input, users.requireAdmin(auth).userId());
    }
    /** 上传到当前草稿；发布之前不会改变线上版本。 */
    @PostMapping(path = "/{code}/attachment", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public SkillDraftService.Draft attach(@PathVariable String code, @RequestParam("revision") long revision,
            @RequestPart("file") MultipartFile file,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) throws IOException {
        String who = users.requireAdmin(auth).userId();
        if (file.getSize() > SkillScriptArchive.MAX_UPLOAD) throw new IllegalArgumentException("附件超过大小限制");
        return drafts.attach(code, revision, file.getOriginalFilename(), file.getBytes(), who);
    }
    @DeleteMapping("/{code}/attachment")
    public SkillDraftService.Draft detach(@PathVariable String code, @RequestParam("revision") long revision,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        return drafts.detach(code, revision, users.requireAdmin(auth).userId());
    }
    @PutMapping("/{code}")
    public SkillDraftService.Draft update(@PathVariable String code, @RequestBody SkillDraftService.Input input, @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        return drafts.update(code, input, users.requireAdmin(auth).userId());
    }
    public record PublishRequest(Long revision) {}
    @PostMapping("/{code}/publish")
    public SkillDraftService.Published publish(@PathVariable String code, @RequestBody(required = false) PublishRequest request,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String auth) {
        String who = users.requireAdmin(auth).userId();
        return drafts.publish(code, request == null ? null : request.revision(), who);
    }
}
