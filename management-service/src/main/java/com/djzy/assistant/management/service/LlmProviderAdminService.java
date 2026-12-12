package com.djzy.assistant.management.service;

import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import com.djzy.assistant.common.llm.LlmProviderConfig;
import com.djzy.assistant.common.persistence.JdbcLlmProviderStore;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 模型供应商配置（ADR-14 / §20.1.6 / §20.7）。
 *
 * <p>校验是 **fail-closed** 的：适配器不认识就 400，端点不是 http(s) 就 400，
 * 模型名带 {@code :} 就 400（那会把运行时的 {@code adapter:model} 引用串拼坏）。
 * 这些都是「写进来时能便宜地发现、运行时才发现就很贵」的错。
 *
 * <p>**审计与变更同事务**（§20.7）：一次 upsert / 启停 / 删除各写一条 {@code config_audit}，
 * 审计写失败则变更回滚。审计快照永远不含明文 Key——它记的是「换了哪把 Key」（{@code keyHint}），
 * 不是 Key 本身（§20.1.6 硬约束第 7 条：密钥不得进入日志 / Trace）。
 */
@Service
public class LlmProviderAdminService {

    private static final String TARGET = "llm_provider";
    private static final Pattern PROVIDER_ID = Pattern.compile("^[a-z][a-z0-9_-]{0,63}$");

    private final JdbcLlmProviderStore store;
    private final ConfigAuditWriter configAuditWriter;

    public LlmProviderAdminService(JdbcLlmProviderStore store, ConfigAuditWriter configAuditWriter) {
        this.store = store;
        this.configAuditWriter = configAuditWriter;
    }

    public List<LlmProviderConfig> list() {
        return store.list();
    }

    public LlmProviderConfig get(String providerId) {
        return store.find(requireText(providerId, "供应商标识"))
                .orElseThrow(() -> new IllegalArgumentException("供应商未配置：" + providerId));
    }

    /**
     * 新增 / 更新。
     *
     * <p>{@code apiKey == null} 表示**密钥不变**（只改端点、模型或开关）；
     * 新增时必须带 Key，否则拒绝。
     */
    @Transactional
    public LlmProviderConfig upsert(LlmProviderConfig config, String who, String requestId) {
        LlmProviderConfig valid = validate(config);
        LlmProviderConfig before = store.find(valid.providerId()).orElse(null);
        if (before != null && !before.baseUrl().equals(valid.baseUrl()) && valid.apiKey() == null)
            throw new IllegalArgumentException("修改接口地址时请填写该地址使用的密钥");
        var priorActive = valid.enabled() ? store.list().stream().filter(LlmProviderConfig::enabled).findFirst().orElse(null) : null;
        store.upsert(valid);
        LlmProviderConfig after = store.find(valid.providerId()).orElseThrow();
        auditDisplaced(priorActive, valid.providerId(), who, requestId);
        audit(who, field(valid.providerId()), before == null ? null : before.toAuditMap(), after.toAuditMap(), requestId);
        return after;
    }

    /**
     * 启用 / 停用。
     *
     * <p>启用即「切换模型」：同事务把其它行关掉（数据库侧还有部分唯一索引兜底）。
     * 停用全部之后系统处于「没有模型可用」——那是**合法状态**，
     * 此时对话会明确报错，而不是偷偷继续用上一个。
     */
    @Transactional
    public LlmProviderConfig setEnabled(String providerId, boolean enabled, String who, String requestId) {
        String id = requireText(providerId, "供应商标识");
        LlmProviderConfig before = store.find(id)
                .orElseThrow(() -> new IllegalArgumentException("供应商未配置：" + id));
        if (before.enabled() == enabled) {
            return before;
        }
        var priorActive = enabled ? store.list().stream().filter(LlmProviderConfig::enabled).findFirst().orElse(null) : null;
        if (!store.setEnabled(id, enabled)) {
            throw new IllegalArgumentException("供应商未配置：" + id);
        }
        LlmProviderConfig after = store.find(id).orElseThrow();
        auditDisplaced(priorActive, id, who, requestId);
        audit(who, field(id), before.toAuditMap(), after.toAuditMap(), requestId);
        return after;
    }

    private void auditDisplaced(LlmProviderConfig priorActive, String selected, String who, String requestId) {
        if (priorActive == null || priorActive.providerId().equals(selected)) return;
        store.find(priorActive.providerId()).ifPresent(after ->
                audit(who, field(after.providerId()), priorActive.toAuditMap(), after.toAuditMap(), requestId));
    }

    @Transactional
    public boolean delete(String providerId, String who, String requestId) {
        String id = requireText(providerId, "供应商标识");
        LlmProviderConfig before = store.find(id).orElse(null);
        if (before == null) {
            return false;
        }
        if (!store.delete(id)) {
            throw new IllegalArgumentException("供应商未配置：" + id);
        }
        audit(who, field(id), before.toAuditMap(), null, requestId);
        return true;
    }

    /** 生效中的供应商（去敏视图，不含明文）；没有就是空。 */
    public Optional<LlmProviderConfig> active() {
        return store.findEnabled().map(config -> new LlmProviderConfig(
                config.providerId(),
                config.adapter(),
                config.baseUrl(),
                config.model(),
                null,
                config.keyHint(),
                config.enabled()));
    }

    private static LlmProviderConfig validate(LlmProviderConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("请求体不能为空");
        }
        String providerId = requireText(config.providerId(), "供应商标识");
        if (!PROVIDER_ID.matcher(providerId).matches()) {
            throw new IllegalArgumentException("供应商标识只能是小写字母/数字/下划线/连字符，且以字母开头：" + providerId);
        }
        return new LlmProviderConfig(providerId, config.adapter(), config.baseUrl(), config.model(),
                config.apiKey(), config.keyHint(), config.enabled()).normalizedConnection();
    }

    private void audit(
            String who,
            String field,
            java.util.Map<String, Object> before,
            java.util.Map<String, Object> after,
            String requestId) {
        configAuditWriter.write(new ConfigAuditEntry(who, TARGET, field, before, after, requestId, java.time.Instant.now()));
    }

    private static String field(String providerId) {
        return "llm_provider:" + providerId;
    }

    private static String requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + "不能为空");
        }
        return value.trim();
    }
}
