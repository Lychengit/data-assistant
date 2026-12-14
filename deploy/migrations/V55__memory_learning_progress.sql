-- 只有跨请求整理同一轮原话时才保存临时进度。它不属于可检索的用户记忆。
-- 随任务撤销、关闭学习、清空记忆或撤权一并删除，不额外复制用户原文。
ALTER TABLE agent_memory_process
    ADD COLUMN partial_turn text,
    ADD COLUMN partial_hash text,
    ADD COLUMN partial_offset integer NOT NULL DEFAULT 0,
    ADD COLUMN partial_notes text,
    ADD CONSTRAINT memory_partial_consistent CHECK (
        (partial_turn IS NULL AND partial_hash IS NULL AND partial_offset = 0 AND partial_notes IS NULL)
        OR
        (partial_turn IS NOT NULL AND partial_hash IS NOT NULL AND partial_offset > 0 AND partial_notes IS NOT NULL)
    );
