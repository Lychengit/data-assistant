package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.persistence.mybatis.SqlRow;
import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeAdminService {
    private final SqlMapper sqlMapper;
    private final ConfigAuditWriter audit;
    public KnowledgeAdminService(DataSource dataSource, ConfigAuditWriter audit) {
        this.sqlMapper = new SqlMapper(dataSource, KnowledgeAdminService.class);
        this.audit = audit;
    }
    public record Input(String name, String description, boolean enabled, boolean relationEnabled, boolean documentEnabled,
            List<String> roles, Long revision) {}
    public record Library(String code, String name, String description, boolean enabled, boolean relationEnabled, boolean documentEnabled,
            List<String> roles, long revision, String lifecycle, long documents, long versions, long directories, long failed, long processing) {}

    public List<Library> list() {
        var codes = sqlMapper.<String>list("listLibraryCodes", params());
        return codes.stream().map(this::find).toList();
    }
    public Library detail(String code) {
        Library library = find(code);
        if (library == null) throw new IllegalArgumentException("知识库不存在");
        return library;
    }
    private Library find(String code) {
        var rows = sqlMapper.<SqlRow>list("findLibrary", params("code", code));
        if (rows.isEmpty()) return null;
        SqlRow library = rows.getFirst();
        var roles = sqlMapper.<String>list("findLibraryRoles", params("code", code));
        return new Library(library.getString("code"), library.getString("name"), library.getString("description"),
                library.getBoolean("enabled"), library.getBoolean("relation_enabled"),
                library.getBoolean("document_enabled"), roles, library.getLong("revision"), library.getString("lifecycle"),
                library.getLong("documents"), library.getLong("versions"), library.getLong("directories"),
                library.getLong("failed"), library.getLong("processing"));
    }

    // 锁定库配置后在同一短事务覆盖角色关系，并写入前后快照供审计。
    @Transactional
    public Library save(String code, Input input, String user, String requestId) {
        if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IllegalArgumentException("知识库编码无效");
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length()>128) throw new IllegalArgumentException("知识库名称无效");
        String description=input.description() == null ? "" : input.description().trim();
        if (description.length()>4000) throw new IllegalArgumentException("知识库说明过长");
        if (input.roles() != null && input.roles().stream().anyMatch(r -> r == null || r.isBlank())) throw new IllegalArgumentException("角色编码无效");
        List<String> roles=input.roles() == null ? List.of() : input.roles().stream().distinct().sorted().toList();
        for (String role : roles) {
            if (role == null || sqlMapper.<Integer>one("countRole", params("role", role))!=1) throw new IllegalArgumentException("角色不存在");
        }
        boolean newlyCreated = input.revision() == null
                && sqlMapper.write("insertLibrary", params("code", code, "name", input.name().trim())) == 1;
        sqlMapper.list("lockLibrary", params("code", code));
        Library before = find(code);
        if (before == null || !"active".equals(before.lifecycle())
                || (!newlyCreated && (input.revision() == null || input.revision() != before.revision())))
            throw new KnowledgeBusyException("知识库配置或状态已变化，请刷新后重试");
        sqlMapper.write("updateLibrary", params(
                        "name", input.name().trim(),
                        "description", description,
                        "enabled", input.enabled(),
                        "relationEnabled", input.relationEnabled(),
                        "documentEnabled", input.documentEnabled(),
                        "code", code));
        sqlMapper.write("clearLibraryRoles", params("code", code));
        for (String role : roles) sqlMapper.write("grantLibraryRole", params("code", code, "role", role));
        Library after=find(code);
        audit.write(new ConfigAuditEntry(user,"knowledge",code,newlyCreated ? null : snapshot(before),snapshot(after),requestId,Instant.now()));
        return after;
    }

    @Transactional
    public Library archive(String code, long revision, boolean archived, String user, String requestId) {
        sqlMapper.list("lockLibrary", params("code", code));
        var before = find(code);
        if (before == null || before.revision() != revision || !before.lifecycle().equals(archived ? "active" : "archived"))
            throw new KnowledgeBusyException("知识库配置或状态已变化，请刷新后重试");
        sqlMapper.write("archiveLibrary", params("code", code, "lifecycle", archived ? "archived" : "active"));
        var after = find(code);
        audit.write(new ConfigAuditEntry(user, "knowledge", code, snapshot(before), snapshot(after), requestId, Instant.now()));
        return after;
    }

    private Map<String,Object> snapshot(Library k) {
        return Map.of("code",k.code(),"name",k.name(),"description",k.description(),"enabled",k.enabled(),"relationEnabled",k.relationEnabled(),"documentEnabled",k.documentEnabled(),"roles",k.roles(),"lifecycle",k.lifecycle());
    }
}
