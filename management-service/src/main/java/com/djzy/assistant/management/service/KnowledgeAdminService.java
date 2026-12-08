package com.djzy.assistant.management.service;

import com.djzy.assistant.common.config.ConfigAuditEntry;
import com.djzy.assistant.common.config.ConfigAuditWriter;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeAdminService {
    private final JdbcTemplate jdbc;
    private final ConfigAuditWriter audit;
    public KnowledgeAdminService(JdbcTemplate jdbc, ConfigAuditWriter audit) { this.jdbc=jdbc; this.audit=audit; }
    public record Input(String name, String description, boolean enabled, boolean relationEnabled, boolean documentEnabled, List<String> roles) {}
    public record Library(String code, String name, String description, boolean enabled, boolean relationEnabled, boolean documentEnabled, List<String> roles) {}

    public List<Library> list() {
        var codes=jdbc.queryForList("SELECT code FROM knowledge_library ORDER BY code", String.class);
        return codes.stream().map(this::find).toList();
    }
    private Library find(String code) {
        var rows=jdbc.query("SELECT * FROM knowledge_library WHERE code=?", (rs,n) -> new Library(rs.getString("code"),rs.getString("name"),rs.getString("description"),rs.getBoolean("enabled"),rs.getBoolean("relation_enabled"),rs.getBoolean("document_enabled"),
                jdbc.queryForList("SELECT r.role_code FROM knowledge_library_role kr JOIN sys_role r ON r.id=kr.role_id WHERE kr.library_code=? ORDER BY r.role_code",String.class,code)), code);
        return rows.isEmpty() ? null : rows.get(0);
    }
    @Transactional
    public Library save(String code, Input input, String user, String requestId) {
        if (code == null || !code.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,63}")) throw new IllegalArgumentException("知识库编码无效");
        if (input == null || input.name() == null || input.name().isBlank() || input.name().length()>128) throw new IllegalArgumentException("知识库名称无效");
        String description=input.description() == null ? "" : input.description().trim();
        if (description.length()>4000) throw new IllegalArgumentException("知识库说明过长");
        if (input.roles() != null && input.roles().stream().anyMatch(r -> r == null || r.isBlank())) throw new IllegalArgumentException("角色编码无效");
        List<String> roles=input.roles() == null ? List.of() : input.roles().stream().distinct().sorted().toList();
        for (String role : roles) {
            if (role == null || jdbc.queryForObject("SELECT COUNT(*) FROM sys_role WHERE role_code=?",Integer.class,role)!=1) throw new IllegalArgumentException("角色不存在");
        }
        int inserted=jdbc.update("INSERT INTO knowledge_library(code,name) VALUES (?,?) ON CONFLICT DO NOTHING",code,input.name().trim());
        jdbc.queryForObject("SELECT code FROM knowledge_library WHERE code=? FOR UPDATE",String.class,code);
        Library before=find(code);
        boolean newlyCreated=inserted == 1;
        jdbc.update("UPDATE knowledge_library SET name=?,description=?,enabled=?,relation_enabled=?,document_enabled=?,updated_at=now() WHERE code=?",input.name().trim(),description,input.enabled(),input.relationEnabled(),input.documentEnabled(),code);
        jdbc.update("DELETE FROM knowledge_library_role WHERE library_code=?",code);
        for (String role : roles) jdbc.update("INSERT INTO knowledge_library_role(library_code,role_id) SELECT ?,id FROM sys_role WHERE role_code=?",code,role);
        Library after=find(code);
        audit.write(new ConfigAuditEntry(user,"knowledge",code,newlyCreated ? null : snapshot(before),snapshot(after),requestId,Instant.now()));
        return after;
    }
    private Map<String,Object> snapshot(Library k) {
        return Map.of("code",k.code(),"name",k.name(),"description",k.description(),"enabled",k.enabled(),"relationEnabled",k.relationEnabled(),"documentEnabled",k.documentEnabled(),"roles",k.roles());
    }
}
