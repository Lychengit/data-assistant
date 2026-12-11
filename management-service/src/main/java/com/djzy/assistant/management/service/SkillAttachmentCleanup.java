package com.djzy.assistant.management.service;

import static com.djzy.assistant.common.persistence.mybatis.SqlMapper.params;

import com.djzy.assistant.common.persistence.mybatis.SqlMapper;
import com.djzy.assistant.common.storage.ObjectStorage;
import javax.sql.DataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 删除草稿引用后，只回收从未发布且没有其他引用的附件。 */
@Service
class SkillAttachmentCleanup {
    private static final Logger LOG = LoggerFactory.getLogger(SkillAttachmentCleanup.class);
    private final SqlMapper rows;
    private final ObjectStorage storage;
    private final TaskExecutor worker;

    SkillAttachmentCleanup(DataSource dataSource, ObjectStorage storage,
            @Qualifier("applicationTaskExecutor") TaskExecutor worker) {
        this.rows = new SqlMapper(dataSource, SkillAttachmentCleanup.class);
        this.storage = storage;
        this.worker = worker;
    }

    void afterCommit(String skillCode, String key) {
        if (key == null || !skillCode.matches("skill_[a-f0-9]{32}")
                || !key.matches("skill-attachments/" + skillCode + "/[a-f0-9-]{36}")) return;
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try { worker.execute(() -> removeUnreferenced(skillCode, key)); }
                catch (RuntimeException failure) { LOG.warn("附件回收未排队 skillCode={}", skillCode); }
            }
        });
    }

    private void removeUnreferenced(String skillCode, String key) {
        try {
            // 发布会复制草稿上的键。新附件总是使用新键，移除最后一个引用后不会重新分配旧键。
            if (!rows.<Boolean>one("referenced", params("key", key))) storage.delete(key);
        } catch (RuntimeException failure) {
            LOG.warn("附件回收暂未完成 skillCode={} type={}", skillCode, failure.getClass().getSimpleName());
        }
    }
}
