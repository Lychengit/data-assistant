package com.djzy.assistant.management.service;

import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.management.repo.SkillRepository;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 技能草稿与已发布技能隔离；保存草稿不会产生授权。 */
@Service
public class SkillDraftService {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private final JdbcTemplate jdbc;
    private final ConfigAuditWriter audit;
    private final ObjectMapper mapper;
    private final SkillRepository skills;
    private final ObjectStorage storage;

    public SkillDraftService(JdbcTemplate jdbc, ConfigAuditWriter audit, ObjectMapper mapper, SkillRepository skills, ObjectStorage storage) {
        this.jdbc = jdbc;
        this.audit = audit;
        this.mapper = mapper;
        this.skills = skills;
        this.storage = storage;
    }

    public record Input(String name, String description, String content, List<String> whenToUse,
            List<String> whenNotToUse, List<String> examples, List<String> endpointCodes, Long revision) {}
    public record Draft(String skillCode, String name, String description, String content,
            List<String> whenToUse, List<String> whenNotToUse, List<String> examples,
            List<String> endpointCodes, long revision, String attachmentName) {}
    public record DraftSummary(String skillCode, String name, String description, long revision) {}
    public record Published(String skillCode, long revision) {}

    /** 发布与接口绑定同事务；不创建角色授权。 */
    @Transactional
    public Published publish(String code, Long expectedRevision, String who) {
        if (code == null || !code.matches("skill_[a-f0-9]{32}") || expectedRevision == null || expectedRevision < 1)
            throw new IllegalArgumentException("技能编码或草稿版本无效");
        var locked = jdbc.queryForList("SELECT revision FROM skill_definition_draft WHERE skill_code = ? FOR UPDATE", Long.class, code);
        if (locked.isEmpty()) throw new IllegalArgumentException("技能草稿不存在");
        if (!locked.getFirst().equals(expectedRevision)) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft draft = get(code);
        Long already = jdbc.queryForObject("SELECT count(*) FROM skill_definition_published WHERE skill_code = ? AND revision = ?", Long.class, code, expectedRevision);
        if (already != null && already > 0) return new Published(code, expectedRevision);
        Long existing = jdbc.queryForObject("SELECT count(*) FROM sys_skill WHERE skill_code = ?", Long.class, code);
        Long prior = jdbc.queryForObject("SELECT count(*) FROM skill_definition_published WHERE skill_code = ?", Long.class, code);
        if (existing != null && existing > 0 && (prior == null || prior == 0))
            throw new IllegalArgumentException("技能编码已被其他技能占用");
        if (existing != null && existing > 0 && !"active".equals(jdbc.queryForObject(
                "SELECT status FROM sys_skill WHERE skill_code = ? FOR UPDATE", String.class, code)))
            throw new IllegalArgumentException("技能已停用，请先启用后再发布");
        if (draft.description().isBlank() || draft.content().isBlank())
            throw new IllegalArgumentException("发布前请填写技能说明和执行步骤");
        for (String endpoint : draft.endpointCodes().stream().sorted().toList()) {
            requireAssignable(code, endpoint);
            var enabled = jdbc.queryForList("SELECT enabled FROM sys_api WHERE endpoint_code = ? FOR UPDATE", Boolean.class, endpoint);
            if (enabled.size() != 1 || !Boolean.TRUE.equals(enabled.getFirst()))
                throw new IllegalArgumentException("接口不存在或已停用：" + endpoint);
        }
        Instant now = Instant.now();
        skills.publishSkill(code, draft.name(), draft.description(), "{}", now);
        skills.replaceBoundEndpointCodes(code, draft.endpointCodes(), who, now);
        String attachmentKey = jdbc.queryForObject("SELECT attachment_key FROM skill_definition_draft WHERE skill_code = ?", String.class, code);
        jdbc.update("INSERT INTO skill_definition_published (skill_code, revision, name, description, content, when_to_use, when_not_to_use, examples, published_by, published_at, attachment_key, attachment_name) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                code, draft.revision(), draft.name(), draft.description(), draft.content(), json(draft.whenToUse()),
                json(draft.whenNotToUse()), json(draft.examples()), who, java.sql.Timestamp.from(now), attachmentKey, draft.attachmentName());
        audit.write(new ConfigAuditEntry(who, "skill", "skill_publish:" + code, null,
                Map.of("revision", draft.revision(), "endpointCodes", draft.endpointCodes()), UUID.randomUUID().toString(), now));
        return new Published(code, draft.revision());
    }

    public List<DraftSummary> list() {
        return jdbc.query("SELECT skill_code, name, description, revision FROM skill_definition_draft ORDER BY updated_at DESC, skill_code",
                (rs, n) -> new DraftSummary(rs.getString("skill_code"), rs.getString("name"),
                        rs.getString("description"), rs.getLong("revision")));
    }

    public Draft get(String code) {
        return jdbc.query("SELECT * FROM skill_definition_draft WHERE skill_code = ?", (rs, n) -> new Draft(
                rs.getString("skill_code"), rs.getString("name"), rs.getString("description"), rs.getString("content"),
                parse(rs.getString("when_to_use")), parse(rs.getString("when_not_to_use")),
                parse(rs.getString("examples")), parse(rs.getString("endpoint_codes")), rs.getLong("revision"), rs.getString("attachment_name")), code)
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("技能草稿不存在"));
    }

    @Transactional
    public Draft create(Input input, String who) {
        Input valid = validate(null, input);
        String code = "skill_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO skill_definition_draft (skill_code, name, description, content, when_to_use, when_not_to_use, examples, endpoint_codes, revision, updated_by, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?, ?)",
                code, valid.name(), valid.description(), valid.content(), json(valid.whenToUse()), json(valid.whenNotToUse()),
                json(valid.examples()), json(valid.endpointCodes()), who, java.sql.Timestamp.from(Instant.now()));
        Draft after = get(code);
        record(who, code, null, after);
        return after;
    }

    @Transactional
    public Draft update(String code, Input input, String who) {
        if (code == null || !code.matches("skill_[a-f0-9]{32}")) throw new IllegalArgumentException("技能编码无效");
        Input valid = validate(code, input);
        if (valid.revision() == null || valid.revision() < 1) throw new IllegalArgumentException("缺少草稿版本");
        Draft before = get(code);
        int changed = jdbc.update("UPDATE skill_definition_draft SET name=?, description=?, content=?, when_to_use=?, when_not_to_use=?, examples=?, endpoint_codes=?, revision=revision+1, updated_by=?, updated_at=? WHERE skill_code=? AND revision=?",
                valid.name(), valid.description(), valid.content(), json(valid.whenToUse()), json(valid.whenNotToUse()),
                json(valid.examples()), json(valid.endpointCodes()), who, java.sql.Timestamp.from(Instant.now()), code, valid.revision());
        if (changed != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft after = get(code);
        record(who, code, before, after);
        return after;
    }

    /** 附件修改产生新的草稿版本；已经发布的版本仍引用原对象。 */
    @Transactional
    public Draft attach(String code, long revision, String filename, byte[] bytes, String who) {
        if (revision < 1 || filename == null || filename.isBlank() || filename.length() > 255 || filename.contains("/")
                || filename.contains("\\") || filename.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("附件或草稿版本无效");
        new SkillScriptArchive().inspect(filename, bytes);
        Draft before = get(code);
        if (before.revision() != revision) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        String key = "skill-attachments/" + code + "/" + UUID.randomUUID();
        if (!storage.putIfAbsent(key, bytes)) throw new IllegalStateException("附件存储冲突");
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try { storage.delete(key); }
                    catch (RuntimeException e) { org.slf4j.LoggerFactory.getLogger(SkillDraftService.class).warn("清理未提交附件失败", e); }
                }
            }
        });
        int updated = jdbc.update("UPDATE skill_definition_draft SET attachment_key=?, attachment_name=?, revision=revision+1, updated_by=?, updated_at=? WHERE skill_code=? AND revision=?",
                key, filename, who, java.sql.Timestamp.from(Instant.now()), code, revision);
        if (updated != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft after = get(code);
        record(who, code, before, after);
        return after;
    }

    @Transactional
    public Draft detach(String code, long revision, String who) {
        Draft before = get(code);
        int changed = jdbc.update("UPDATE skill_definition_draft SET attachment_key=NULL, attachment_name=NULL, revision=revision+1, updated_by=?, updated_at=? WHERE skill_code=? AND revision=?",
                who, java.sql.Timestamp.from(Instant.now()), code, revision);
        if (changed != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft after = get(code);
        record(who, code, before, after);
        return after;
    }

    private Input validate(String skillCode, Input input) {
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length() > 128)
            throw new IllegalArgumentException("请输入技能名称");
        List<String> endpoints = clean(input.endpointCodes(), 128, 100);
        for (String code : endpoints) {
            requireAssignable(skillCode, code);
            if (!code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) throw new IllegalArgumentException("接口编码无效");
            Long count = jdbc.queryForObject("SELECT count(*) FROM sys_api WHERE endpoint_code = ? AND enabled = TRUE", Long.class, code);
            if (count == null || count != 1) throw new IllegalArgumentException("接口不存在或已停用：" + code);
        }
        return new Input(input.name().trim(), text(input.description(), 4000), text(input.content(), 20000),
                clean(input.whenToUse(), 500, 20), clean(input.whenNotToUse(), 500, 20),
                clean(input.examples(), 500, 20), endpoints, input.revision());
    }

    private static void requireAssignable(String skillCode, String endpointCode) {
        boolean planEndpoint = ScheduledTaskCapability.isManagementEndpoint(endpointCode);
        boolean planSkill = ScheduledTaskCapability.SKILL_CODE.equals(skillCode);
        if (planEndpoint && !planSkill)
            throw new IllegalArgumentException("此接口只能绑定到「聊天定时任务」技能：" + endpointCode);
        if (planSkill && !planEndpoint)
            throw new IllegalArgumentException("「聊天定时任务」只能绑定计划管理接口：" + endpointCode);
    }

    private static String text(String value, int limit) {
        String result = value == null ? "" : value.trim();
        if (result.length() > limit) throw new IllegalArgumentException("技能内容过长");
        return result;
    }
    private static List<String> clean(List<String> values, int limit, int count) {
        if (values == null) return List.of();
        if (values.size() > count) throw new IllegalArgumentException("条目过多");
        var result = new LinkedHashSet<String>();
        for (String value : values) {
            String item = text(value, limit);
            if (item.isBlank()) throw new IllegalArgumentException("条目不能为空");
            result.add(item);
        }
        return List.copyOf(result);
    }
    private String json(Object value) {
        try { return mapper.writeValueAsString(value); }
        catch (Exception e) { throw new IllegalStateException("技能草稿编码失败", e); }
    }
    private List<String> parse(String value) {
        try { return List.copyOf(mapper.readValue(value, STRINGS)); }
        catch (Exception e) { throw new IllegalStateException("技能草稿数据无效", e); }
    }
    private void record(String who, String code, Draft before, Draft after) {
        audit.write(new ConfigAuditEntry(who, "skill", "skill_draft:" + code,
                before == null ? null : mapper.convertValue(before, new TypeReference<Map<String, Object>>() {}),
                mapper.convertValue(after, new TypeReference<Map<String, Object>>() {}), UUID.randomUUID().toString(), Instant.now()));
    }
}
