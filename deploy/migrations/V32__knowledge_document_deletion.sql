-- A tombstone remains so old source links never resolve to another file.
ALTER TABLE knowledge_document ADD COLUMN deletion_state VARCHAR(16) NOT NULL DEFAULT 'active'
    CHECK (deletion_state IN ('active', 'deleting', 'failed', 'deleted'));
ALTER TABLE knowledge_document ADD COLUMN deletion_failure_reason TEXT;
ALTER TABLE knowledge_document ADD COLUMN deletion_relation_done BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE knowledge_document ADD COLUMN deletion_page_done BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE knowledge_document ADD COLUMN deletion_files_done BOOLEAN NOT NULL DEFAULT FALSE;
