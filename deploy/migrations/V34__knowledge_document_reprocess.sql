ALTER TABLE knowledge_document ADD COLUMN reprocess_state VARCHAR(16) NOT NULL DEFAULT 'idle'
    CHECK (reprocess_state IN ('idle', 'preparing', 'failed'));
ALTER TABLE knowledge_document ADD COLUMN reprocess_kind VARCHAR(16)
    CHECK (reprocess_kind IS NULL OR reprocess_kind IN ('full', 'relation', 'document'));
ALTER TABLE knowledge_document ADD COLUMN reprocess_failure_reason TEXT;
ALTER TABLE knowledge_document ADD COLUMN reprocess_relation_done BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE knowledge_document ADD COLUMN reprocess_page_done BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE knowledge_document ADD COLUMN reprocess_parsed_done BOOLEAN NOT NULL DEFAULT FALSE;
