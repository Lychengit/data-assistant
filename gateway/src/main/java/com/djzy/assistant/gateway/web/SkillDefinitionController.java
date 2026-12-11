package com.djzy.assistant.gateway.web;

import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import com.djzy.assistant.gateway.scheduled.ScheduledGatewayIdentity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 已发布数据库技能：每次读取均基于当前用户重新授权。 */
@RestController
public final class SkillDefinitionController {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private final AuthorizationService authorization;
    private final ObjectProvider<JdbcTemplate> databases;
    private final ObjectMapper mapper;
    private final AuthorizedInterfaceCatalog catalogs;

    public SkillDefinitionController(AuthorizationService authorization, ObjectProvider<JdbcTemplate> databases,
            ObjectMapper mapper, AuthorizedInterfaceCatalog catalogs) {
        this.authorization = authorization;
        this.databases = databases;
        this.mapper = mapper;
        this.catalogs = catalogs;
    }

    public record Summary(String skillCode, String name, String description, List<String> whenToUse, List<String> whenNotToUse, boolean hasAttachment) {}
    public record Detail(String skillCode, long revision, String name, String description, String content,
                         List<String> whenToUse, List<String> whenNotToUse, List<String> examples) {}
    public record Request(String skillCode) {}
    /** 仅供可信服务读取的对象定位信息，不应放入模型上下文。 */
    public record Attachment(String skillCode, long revision, String name, String objectKey) {}

    @GetMapping("/v1/permission/skill-definitions")
    public ResponseEntity<Object> summaries(@CurrentUser UserContext user) {
        try {
            JdbcTemplate db = database();
            var result = new java.util.ArrayList<Summary>();
            for (String code : authorization.viewableSkills(user.userId())) {
                if (!available(user, code)) continue;
                result.addAll(db.query("SELECT p.skill_code, p.name, p.description, p.when_to_use, p.when_not_to_use, (p.attachment_key IS NOT NULL AND p.attachment_name IS NOT NULL) FROM skill_definition_published p JOIN sys_skill s ON s.skill_code=p.skill_code AND s.status='active' WHERE p.skill_code=? AND p.revision=(SELECT MAX(v.revision) FROM skill_definition_published v WHERE v.skill_code=p.skill_code)",
                        (rs, n) -> new Summary(rs.getString(1), rs.getString(2), brief(rs.getString(3)),
                                briefList(parse(rs.getString(4))), briefList(parse(rs.getString(5))), rs.getBoolean(6)), code));
            }
            return ResponseEntity.ok(Map.of("skills", result));
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    @PostMapping("/v1/permission/skill-definitions/resolve")
    public ResponseEntity<Object> resolve(@CurrentUser UserContext user, @RequestBody(required = false) Request request) {
        String code = request == null ? null : request.skillCode();
        if (code == null || !code.matches("skill_[a-f0-9]{32}")) return notFound();
        try {
            if (!authorization.viewableSkills(user.userId()).contains(code) || !available(user, code)) return notFound();
            var rows = database().query("SELECT p.skill_code, p.revision, p.name, p.description, p.content, p.when_to_use, p.when_not_to_use, p.examples FROM skill_definition_published p JOIN sys_skill s ON s.skill_code=p.skill_code AND s.status='active' WHERE p.skill_code=? AND p.revision=(SELECT MAX(v.revision) FROM skill_definition_published v WHERE v.skill_code=p.skill_code)",
                    (rs, n) -> new Detail(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4), rs.getString(5),
                            parse(rs.getString(6)), parse(rs.getString(7)), parse(rs.getString(8))), code);
            return rows.isEmpty() ? notFound() : ResponseEntity.ok(rows.getFirst());
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    /** 每次按当前用户重新授权，只返回最新发布版本的附件。 */
    @PostMapping("/v1/permission/skill-definitions/attachment/resolve")
    public ResponseEntity<Object> resolveAttachment(@CurrentUser UserContext user, @RequestBody(required = false) Request request) {
        String code = request == null ? null : request.skillCode();
        if (code == null || !code.matches("skill_[a-f0-9]{32}")) return notFound();
        try {
            if (!authorization.viewableSkills(user.userId()).contains(code) || !available(user, code)) return notFound();
            var rows = database().query("SELECT p.skill_code, p.revision, p.attachment_name, p.attachment_key FROM skill_definition_published p JOIN sys_skill s ON s.skill_code=p.skill_code AND s.status='active' WHERE p.skill_code=? AND p.revision=(SELECT MAX(v.revision) FROM skill_definition_published v WHERE v.skill_code=p.skill_code) AND p.attachment_key IS NOT NULL AND p.attachment_name IS NOT NULL",
                    (rs, n) -> new Attachment(rs.getString(1), rs.getLong(2), rs.getString(3), rs.getString(4)), code);
            return rows.isEmpty() ? notFound() : ResponseEntity.ok(rows.getFirst());
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    private boolean available(UserContext user, String code) {
        return ScheduledGatewayIdentity.skillVisible(user, code)
                && (!ScheduledTaskCapability.SKILL_CODE.equals(code) || catalogs.hasAvailableManagementEndpoint());
    }

    private JdbcTemplate database() {
        JdbcTemplate db = databases.getIfAvailable();
        if (db == null) throw new IllegalStateException("技能存储不可用");
        return db;
    }
    private List<String> parse(String value) {
        try { return List.copyOf(mapper.readValue(value, STRINGS)); }
        catch (Exception e) { throw new IllegalStateException("技能数据无效", e); }
    }
    private static List<String> briefList(List<String> values) { return values.stream().limit(3).map(SkillDefinitionController::brief).toList(); }
    private static String brief(String value) { return value.length() <= 160 ? value : value.substring(0, 160) + "…"; }
    private static ResponseEntity<Object> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
    }
}
