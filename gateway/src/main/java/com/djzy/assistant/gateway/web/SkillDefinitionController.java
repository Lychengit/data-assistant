package com.djzy.assistant.gateway.web;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.error.UnifiedErrors;
import com.djzy.assistant.common.permission.AuthorizationService;
import com.djzy.assistant.common.skill.SkillScriptContract;
import com.djzy.assistant.common.web.auth.CurrentUser;
import com.djzy.assistant.common.web.auth.UserContext;
import com.djzy.assistant.gateway.core.AuthorizedInterfaceCatalog;
import com.djzy.assistant.gateway.scheduled.ScheduledGatewayIdentity;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import javax.sql.DataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 已发布数据库技能：每次读取均基于当前用户重新授权。 */
@RestController
public final class SkillDefinitionController {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final TypeReference<List<SkillScriptContract.Entry>> SCRIPTS = new TypeReference<>() {};
    private final AuthorizationService authorization;
    private final SqlMapper sqlMapper;
    private final ObjectMapper mapper;
    private final AuthorizedInterfaceCatalog catalogs;

    public SkillDefinitionController(AuthorizationService authorization, ObjectProvider<DataSource> dataSources,
            ObjectMapper mapper, AuthorizedInterfaceCatalog catalogs) {
        this.authorization = authorization;
        DataSource source = dataSources.getIfAvailable();
        this.sqlMapper = source == null ? null : new SqlMapper(source, SkillDefinitionController.class);
        this.mapper = mapper;
        this.catalogs = catalogs;
    }

    public record Summary(String skillCode, String name, String description, List<String> whenToUse, List<String> whenNotToUse, boolean hasAttachment) {}
    public record Detail(String skillCode, long revision, String name, String description, String content,
                         List<String> whenToUse, List<String> whenNotToUse, List<String> examples, boolean hasAttachment,
                         List<AuthorizedInterfaceCatalog.SkillDependency> dependencies, List<SkillScriptContract.Entry> scriptEntries) {}
    public record Request(String skillCode) {}
    /** 仅供可信服务读取的对象定位信息，不应放入模型上下文。 */
    public record Attachment(String skillCode, long revision, String name, String objectKey) {}

    @GetMapping("/v1/permission/skill-definitions")
    public ResponseEntity<Object> summaries(@CurrentUser UserContext user) {
        try {
            SqlMapper skills = database();
            var result = new java.util.ArrayList<Summary>();
            for (String code : authorization.viewableSkills(user.userId())) {
                if (!available(user, code)) continue;
                result.addAll(skills.rows("findSummary", params("code", code), rs -> new Summary(rs.getString("skill_code"), rs.getString("name"), brief(rs.getString("description")),
                                briefList(parse(rs.getString("when_to_use"))), briefList(parse(rs.getString("when_not_to_use"))), rs.getBoolean("has_attachment"))));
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
            var dependencies = catalogs.skillDependencies(user, code);
            var rows = database().rows("findDetail", params("code", code), rs -> new Detail(rs.getString("skill_code"), rs.getLong("revision"), rs.getString("name"), rs.getString("description"), rs.getString("content"),
                            parse(rs.getString("when_to_use")), parse(rs.getString("when_not_to_use")), parse(rs.getString("examples")),
                            rs.getBoolean("has_attachment"), dependencies, parseScripts(rs.getString("script_contract"))));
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
            var rows = database().rows("findAttachment", params("code", code), rs -> new Attachment(rs.getString("skill_code"), rs.getLong("revision"), rs.getString("attachment_name"), rs.getString("attachment_key")));
            return rows.isEmpty() ? notFound() : ResponseEntity.ok(rows.getFirst());
        } catch (RuntimeException e) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of("error", UnifiedErrors.SERVICE_UNAVAILABLE));
        }
    }

    private boolean available(UserContext user, String code) {
        var feature = SystemFeature.forSkill(code);
        return ScheduledGatewayIdentity.skillVisible(user, code)
                && (feature == null || catalogs.hasAvailableManagementEndpoint(feature));
    }

    private SqlMapper database() {
        // 没有持久层的网关仍可使用替代授权实现，技能正文查询明确返回服务不可用。
        if (sqlMapper == null) throw new IllegalStateException("技能存储不可用");
        return sqlMapper;
    }

    private List<String> parse(String value) {
        try { return List.copyOf(mapper.readValue(value, STRINGS)); }
        catch (Exception e) { throw new IllegalStateException("技能数据无效", e); }
    }
    private List<SkillScriptContract.Entry> parseScripts(String value) {
        if (value == null) return null;
        try { return List.copyOf(mapper.readValue(value, SCRIPTS)); }
        catch (Exception e) { throw new IllegalStateException("脚本发布数据无效", e); }
    }
    private static List<String> briefList(List<String> values) { return values.stream().limit(3).map(SkillDefinitionController::brief).toList(); }
    private static String brief(String value) { return value.length() <= 160 ? value : value.substring(0, 160) + "…"; }
    private static ResponseEntity<Object> notFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", UnifiedErrors.NOT_FOUND_OR_FORBIDDEN));
    }
}
