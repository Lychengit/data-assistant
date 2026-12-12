package com.djzy.assistant.knowledge;

import com.djzy.assistant.common.storage.ObjectStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class KnowledgeUploadCleanup {
    private static final Logger log = LoggerFactory.getLogger(KnowledgeUploadCleanup.class);
    private final KnowledgeUploadMapper uploads;
    private final ObjectStorage storage;

    public KnowledgeUploadCleanup(KnowledgeUploadMapper uploads, ObjectStorage storage) {
        this.uploads = uploads;
        this.storage = storage;
    }

    void cleanRejected() {
        for (var candidate : uploads.rejectedUploads()) {
            try {
                // 先复核业务引用并推迟下次领取，再在事务外删除。该路径不会用于新的上传。
                if (uploads.deferCleanup(candidate.attemptId(), candidate.storageKey()) != 1) continue;
                storage.delete(candidate.storageKey());
                uploads.cleaned(candidate.attemptId());
            } catch (RuntimeException e) {
                log.warn("上传遗留对象清理待重试 attemptId={}", candidate.attemptId(), e);
            }
        }
    }
}
