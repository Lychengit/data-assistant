package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.api.SystemFeature;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.management.repo.SkillRepository;
import com.djzy.assistant.common.skill.SkillScriptArchive;
import com.djzy.assistant.common.skill.SkillScriptContract;
import com.djzy.assistant.common.storage.ObjectStorage;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** 技能草稿与已发布技能隔离；保存草稿不会产生授权。 */
@Service
public class SkillDraftService {
    private static final TypeReference<List<String>> STRINGS = new TypeReference<>() {};
    private static final TypeReference<List<SkillScriptContract.Entry>> SCRIPTS = new TypeReference<>() {};
    private final SqlMapper sqlMapper;
    private final ConfigAuditWriter audit;
    private final ObjectMapper mapper;
    private final SkillRepository skills;
    private final ObjectStorage storage;
    private final TransactionTemplate transactions;
    private final SkillAttachmentCleanup attachments;

    public SkillDraftService(DataSource dataSource, ConfigAuditWriter audit, ObjectMapper mapper, SkillRepository skills,
            ObjectStorage storage, PlatformTransactionManager transactionManager, SkillAttachmentCleanup attachments) {
        this.sqlMapper = new SqlMapper(dataSource, SkillDraftService.class);
        this.audit = audit;
        this.mapper = mapper;
        this.skills = skills;
        this.storage = storage;
        this.transactions = new TransactionTemplate(transactionManager);
        this.attachments = attachments;
    }

    public record Input(String name, String description, String content, List<String> whenToUse,
            List<String> whenNotToUse, List<String> examples, List<String> endpointCodes, Long revision,
            List<SkillScriptContract.Entry> scriptEntries) {
        public Input(String name, String description, String content, List<String> whenToUse,
                List<String> whenNotToUse, List<String> examples, List<String> endpointCodes, Long revision) {
            this(name, description, content, whenToUse, whenNotToUse, examples, endpointCodes, revision, null);
        }
    }
    public record Draft(String skillCode, String name, String description, String content,
            List<String> whenToUse, List<String> whenNotToUse, List<String> examples,
            List<String> endpointCodes, long revision, String attachmentName, List<SkillScriptContract.Entry> scriptEntries) {}
    public record DraftSummary(String skillCode, String name, String description, long revision) {}
    public record Published(String skillCode, long revision) {}

    /** 发布与接口绑定同事务；不创建角色授权。 */
    public Published publish(String code, Long expectedRevision, String who) {
        if (code == null || !code.matches("skill_[a-f0-9]{32}") || expectedRevision == null || expectedRevision < 1)
            throw new IllegalArgumentException("技能编码或草稿版本无效");
        Draft before = get(code);
        if (before.revision() != expectedRevision) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Long published = sqlMapper.one("countPublishedRevision", params("code", code, "expectedRevision", expectedRevision));
        if (published != null && published > 0) return new Published(code, expectedRevision);
        // 历史附件可能在契约功能上线前保存。下载和解包在事务外，发布时复核同一草稿版本。
        var discovered = before.attachmentName() != null && before.scriptEntries() == null ? discoverLegacy(before) : null;
        return transactions.execute(tx -> publishRevision(code, expectedRevision, who, discovered));
    }

    private Published publishRevision(String code, long expectedRevision, String who, List<SkillScriptContract.Entry> discovered) {
        // 发布事务先锁草稿版本。后台页面有并发修改时，让用户刷新后重新确认。
        var locked = sqlMapper.<Long>list("lockRevision", params("code", code));
        if (locked.isEmpty()) throw new IllegalArgumentException("技能草稿不存在");
        if (!locked.getFirst().equals(expectedRevision)) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft draft = get(code);
        Long already = sqlMapper.<Long>one("countPublishedRevision", params("code", code, "expectedRevision", expectedRevision));
        if (already != null && already > 0) return new Published(code, expectedRevision);
        Long existing = sqlMapper.<Long>one("countSkill", params("code", code));
        Long prior = sqlMapper.<Long>one("countPublishedVersions", params("code", code));
        if (existing != null && existing > 0 && (prior == null || prior == 0))
            throw new IllegalArgumentException("技能编码已被其他技能占用");
        if (existing != null && existing > 0) {
            String status = sqlMapper.one("findSkillStatus", params("code", code));
            if (!"active".equals(status) && !"disabled".equals(status))
                throw new IllegalArgumentException("归档的技能无法发布，请先恢复");
        }
        if (draft.description().isBlank() || draft.content().isBlank())
            throw new IllegalArgumentException("发布前请填写技能说明和执行步骤");
        checkBuiltinBindings(code, draft.endpointCodes());
        // 发布前复核绑定的接口可用且允许被该技能使用，运行时仍由网关按实时授权判断。
        for (String endpoint : draft.endpointCodes().stream().sorted().toList()) {
            requireAssignable(code, endpoint);
            var enabled = sqlMapper.<Boolean>list("lockEndpoint", params("endpoint", endpoint));
            if (enabled.size() != 1 || !Boolean.TRUE.equals(enabled.getFirst()))
                throw new IllegalArgumentException("接口不存在或已停用：" + endpoint);
        }
        Instant now = Instant.now();
        skills.publishSkill(code, draft.name(), draft.description(), "{}", now);
        skills.replaceBoundEndpointCodes(code, draft.endpointCodes(), who, now);
        String attachmentKey = sqlMapper.<String>one("findDraftAttachmentKey", params("code", code));
        var scripts = draft.scriptEntries() == null ? discovered : draft.scriptEntries();
        if (discovered != null && draft.scriptEntries() == null) {
            sqlMapper.write("backfillScriptContract", params("code", code, "scriptContract", json(discovered)));
        }
        sqlMapper.write("publishVersion", params(
                        "code", code,
                        "revision", draft.revision(),
                        "name", draft.name(),
                        "description", draft.description(),
                        "content", draft.content(),
                        "whenToUse", json(draft.whenToUse()),
                        "whenNotToUse", json(draft.whenNotToUse()),
                        "examples", json(draft.examples()),
                        "who", who,
                        "publishedAt", java.sql.Timestamp.from(now),
                        "attachmentKey", attachmentKey,
                        "attachmentName", draft.attachmentName(), "scriptContract", scripts == null ? null : json(scripts)));
        audit.write(new ConfigAuditEntry(who, "skill", "skill_publish:" + code, null,
                Map.of("revision", draft.revision(), "endpointCodes", draft.endpointCodes()), UUID.randomUUID().toString(), now));
        return new Published(code, draft.revision());
    }

    public List<DraftSummary> list() {
        return sqlMapper.rows("listDrafts", params(), rs -> new DraftSummary(rs.getString("skill_code"), rs.getString("name"),
                        rs.getString("description"), rs.getLong("revision")));
    }

    public Draft get(String code) {
        return sqlMapper.rows("findDraft", params("code", code), rs -> new Draft(
                rs.getString("skill_code"), rs.getString("name"), rs.getString("description"), rs.getString("content"),
                parse(rs.getString("when_to_use")), parse(rs.getString("when_not_to_use")),
                parse(rs.getString("examples")), parse(rs.getString("endpoint_codes")), rs.getLong("revision"), rs.getString("attachment_name"),
                parseScripts(rs.getString("script_contract"))))
                .stream().findFirst().orElseThrow(() -> new IllegalArgumentException("技能草稿不存在"));
    }

    @Transactional
    public Draft create(Input input, String who) {
        Input valid = validate(null, input);
        if (valid.scriptEntries() != null && !valid.scriptEntries().isEmpty()) throw new IllegalArgumentException("请先保存脚本附件");
        String code = "skill_" + UUID.randomUUID().toString().replace("-", "");
        sqlMapper.write("insertDraft", params(
                        "code", code,
                        "name", valid.name(),
                        "description", valid.description(),
                        "content", valid.content(),
                        "whenToUse", json(valid.whenToUse()),
                        "whenNotToUse", json(valid.whenNotToUse()),
                        "examples", json(valid.examples()),
                        "endpointCodes", json(valid.endpointCodes()),
                        "who", who,
                        "updatedAt", java.sql.Timestamp.from(Instant.now())));
        Draft after = get(code);
        record(who, code, null, after);
        return after;
    }

    @Transactional
    public Draft update(String code, Input input, String who) {
        if (code == null || !code.matches("skill_[a-f0-9]{32}")) throw new IllegalArgumentException("技能编码无效");
        Input valid = validate(code, input);
        if (valid.revision() == null || valid.revision() < 1) throw new IllegalArgumentException("缺少草稿版本");
        requireEditable(code, valid.revision());
        Draft before = get(code);
        checkBuiltinBindings(code, valid.endpointCodes());
        var scripts = SkillScriptContract.apply(before.scriptEntries(), valid.scriptEntries());
        int changed = sqlMapper.write("updateDraft", params(
                        "name", valid.name(),
                        "description", valid.description(),
                        "content", valid.content(),
                        "whenToUse", json(valid.whenToUse()),
                        "whenNotToUse", json(valid.whenNotToUse()),
                        "examples", json(valid.examples()),
                        "endpointCodes", json(valid.endpointCodes()),
                        "who", who,
                        "updatedAt", java.sql.Timestamp.from(Instant.now()),
                        "code", code,
                        "revision", valid.revision(), "scriptContract", scripts == null ? null : json(scripts)));
        if (changed != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft after = get(code);
        record(who, code, before, after);
        return after;
    }

    /** 附件修改产生新的草稿版本；已经发布的版本仍引用原对象。 */
    public Draft attach(String code, long revision, String filename, byte[] bytes, String who) {
        if (SystemFeature.forSkill(code) != null) throw new IllegalArgumentException("内置管理技能不接收脚本附件");
        if (revision < 1 || filename == null || filename.isBlank() || filename.length() > 255 || filename.contains("/")
                || filename.contains("\\") || filename.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("附件或草稿版本无效");
        var scripts = SkillScriptContract.discover(new SkillScriptArchive().inspect(filename, bytes));
        if (get(code).revision() != revision) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        String key = "skill-attachments/" + code + "/" + UUID.randomUUID();
        // 先写对象，再开启短事务复核草稿版本。提交结果未知时保留对象供已生效记录读取。
        if (!storage.putIfAbsent(key, bytes)) throw new IllegalStateException("附件存储冲突");
        AtomicBoolean rolledBack = new AtomicBoolean();
        try {
            return transactions.execute(tx -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) { rolledBack.set(status == STATUS_ROLLED_BACK); }
                });
                requireEditable(code, revision);
                Draft before = get(code);
                String oldKey = sqlMapper.one("findDraftAttachmentKey", params("code", code));
                int updated = sqlMapper.write("putAttachment", params(
                        "key", key,
                        "filename", filename,
                        "who", who,
                        "updatedAt", java.sql.Timestamp.from(Instant.now()),
                        "code", code,
                        "revision", revision, "scriptContract", json(scripts)));
                if (updated != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
                Draft after = get(code);
                record(who, code, before, after);
                attachments.afterCommit(code, oldKey);
                return after;
            });
        } finally {
            if (rolledBack.get()) {
                try { storage.delete(key); }
                catch (RuntimeException failure) {
                    org.slf4j.LoggerFactory.getLogger(SkillDraftService.class).warn("清理未提交附件失败，保留对象以便排查");
                }
            }
        }
    }

    @Transactional
    public Draft detach(String code, long revision, String who) {
        if (SystemFeature.forSkill(code) != null) throw new IllegalArgumentException("内置管理技能不接收脚本附件");
        requireEditable(code, revision);
        Draft before = get(code);
        String oldKey = sqlMapper.one("findDraftAttachmentKey", params("code", code));
        int changed = sqlMapper.write("removeAttachment", params("who", who, "updatedAt", java.sql.Timestamp.from(Instant.now()), "code", code, "revision", revision));
        if (changed != 1) throw new IllegalArgumentException("草稿已被修改，请刷新后重试");
        Draft after = get(code);
        record(who, code, before, after);
        attachments.afterCommit(code, oldKey);
        return after;
    }

    private void requireEditable(String code, long expectedRevision) {
        var locked = sqlMapper.<Long>list("lockRevision", params("code", code));
        if (locked.isEmpty() || locked.getFirst() != expectedRevision)
            throw new IllegalArgumentException("草稿已被修改或移除，请刷新后重试");
        String status = sqlMapper.<String>list("findSkillStatus", params("code", code)).stream().findFirst().orElse(null);
        if ("archived".equals(status) || "deleted".equals(status))
            throw new IllegalArgumentException("请先恢复归档的技能再编辑草稿");
    }

    private Input validate(String skillCode, Input input) {
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length() > 128)
            throw new IllegalArgumentException("请输入技能名称");
        List<String> endpoints = clean(input.endpointCodes(), 128, 100);
        for (String code : endpoints) {
            requireAssignable(skillCode, code);
            if (!code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) throw new IllegalArgumentException("接口编码无效");
            Long count = sqlMapper.<Long>one("countEnabledEndpoint", params("code", code));
            if (count == null || count != 1) throw new IllegalArgumentException("接口不存在或已停用：" + code);
        }
        return new Input(input.name().trim(), text(input.description(), 4000), text(input.content(), 20000),
                clean(input.whenToUse(), 500, 20), clean(input.whenNotToUse(), 500, 20),
                clean(input.examples(), 500, 20), endpoints, input.revision(), input.scriptEntries());
    }

    private List<SkillScriptContract.Entry> discoverLegacy(Draft draft) {
        String key = sqlMapper.one("findDraftAttachmentKey", params("code", draft.skillCode()));
        if (key == null) throw new IllegalArgumentException("附件已变化，请刷新后再发布");
        try (var stream = storage.openStream(key).orElseThrow(() -> new IllegalStateException("技能附件暂时无法读取"))) {
            return SkillScriptContract.discover(new SkillScriptArchive().inspect(draft.attachmentName(),
                    stream.readNBytes(SkillScriptArchive.MAX_UPLOAD + 1)));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("技能附件暂时无法读取", e);
        }
    }

    private List<SkillScriptContract.Entry> parseScripts(String value) {
        if (value == null) return null;
        try { return List.copyOf(mapper.readValue(value, SCRIPTS)); }
        catch (Exception e) { throw new IllegalStateException("脚本入口数据无效", e); }
    }

    private void checkBuiltinBindings(String code, List<String> endpoints) {
        if (SystemFeature.forSkill(code) != null
                && !new LinkedHashSet<>(skills.listBoundEndpointCodes(code)).equals(new LinkedHashSet<>(endpoints)))
            throw new IllegalArgumentException("内置管理技能的接口由系统维护");
    }

    private static void requireAssignable(String skillCode, String endpointCode) {
        if (SystemFeature.forEndpoint(endpointCode) != SystemFeature.forSkill(skillCode))
            throw new IllegalArgumentException("内置管理技能和专属接口必须匹配：" + endpointCode);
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
