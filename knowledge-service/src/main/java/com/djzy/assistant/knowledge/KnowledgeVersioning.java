package com.djzy.assistant.knowledge;

import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeVersioning {
    private final KnowledgeVersionMapper versions;
    public KnowledgeVersioning(KnowledgeVersionMapper versions) { this.versions=versions; }

    /** Publish only a ready staged version, retaining the old file as a historical source. */
    @Transactional
    public boolean activateIfReady(String library, UUID id) {
        String groupValue=versions.lockReady(library,id);
        if(groupValue==null) return false;
        UUID group=UUID.fromString(groupValue);
        if(versions.retireCurrent(group)!=1 || versions.activate(id)!=1)
            throw new IllegalStateException("资料版本状态已变化，不能切换");
        return true;
    }
}
