package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.api.ScheduledTaskCapability;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SkillLifecycle {
    private final SqlMapper rows;
    private final ConfigAuditWriter audit;
    private final SkillAttachmentCleanup attachments;

    public SkillLifecycle(DataSource source, ConfigAuditWriter audit, SkillAttachmentCleanup attachments) {
        this.rows = new SqlMapper(source, SkillLifecycle.class);
        this.audit = audit;
        this.attachments = attachments;
    }

    public record Version(long revision, String name, String attachment, Instant publishedAt) {}
    public record PublishedText(String name, String description, String content) {}
    public record Detail(String code, String status, long revision, List<String> roles, List<String> endpoints, List<Version> versions,
            boolean protectedSkill, PublishedText publishedText) {}

    public Detail detail(String code) {
        var current = rows.<SqlRow>list("state", params("code", code)).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("技能不存在"));
        return new Detail(code, current.getString("status"), current.getLong("lifecycle_revision"),
                rows.list("roles", params("code", code)), rows.list("endpoints", params("code", code)),
                rows.rows("versions", params("code", code), row -> new Version(row.getLong("revision"), row.getString("name"),
                        row.getString("attachment_name"), row.getTimestamp("published_at").toInstant())),
                ScheduledTaskCapability.SKILL_CODE.equals(code), rows.rows("latestText", params("code", code),
                        row -> new PublishedText(row.getString("name"), row.getString("description"), row.getString("content")))
                        .stream().findFirst().orElse(null));
    }

    @Transactional
    public void change(String code, long revision, String action, String user) {
        if (ScheduledTaskCapability.SKILL_CODE.equals(code)) throw new IllegalArgumentException("预置技能请通过角色控制使用范围");
        // 发布也先锁草稿，再更新技能行，保持同一加锁顺序。
        rows.list("lockDraft", params("code", code));
        rows.list("lockSkill", params("code", code));
        var previous = detail(code);
        if (revision != previous.revision()) throw new KnowledgeBusyException("技能状态已变化，请刷新后重试");
        String state = switch (action) {
            case "archive" -> ("active".equals(previous.status()) || "disabled".equals(previous.status())) ? "archived" : null;
            case "restore" -> "archived".equals(previous.status()) ? "disabled" : null;
            case "delete" -> "archived".equals(previous.status()) ? "deleted" : null;
            default -> null;
        };
        if (state == null) throw new IllegalArgumentException("此技能当前不支持该操作");
        rows.write("change", params("code", code, "state", state));
        if ("deleted".equals(state)) {
            rows.write("removeGrants", params("code", code));
            rows.write("removeBindings", params("code", code));
            removeDraft(code);
        }
        audit.write(new ConfigAuditEntry(user, "skill", "skill:" + code, Map.of("status", previous.status()),
                Map.of("status", state), UUID.randomUUID().toString(), Instant.now()));
    }

    @Transactional
    public void discardDraft(String code, long revision, String user) {
        var current = rows.<Long>list("lockDraft", params("code", code));
        if (current.isEmpty() || current.getFirst() != revision)
            throw new KnowledgeBusyException("草稿已变化，请刷新后重试");
        if (!rows.list("published", params("code", code)).isEmpty())
            throw new IllegalArgumentException("该技能已有发布版本，请从技能详情归档或删除");
        removeDraft(code);
        audit.write(new ConfigAuditEntry(user, "skill", "skill_draft:" + code, Map.of("revision", revision),
                Map.of("discarded", true), UUID.randomUUID().toString(), Instant.now()));
    }

    private void removeDraft(String code) {
        var keys = rows.<String>list("draftAttachmentKey", params("code", code));
        rows.write("removeDraft", params("code", code));
        if (!keys.isEmpty()) attachments.afterCommit(code, keys.getFirst());
    }
}
