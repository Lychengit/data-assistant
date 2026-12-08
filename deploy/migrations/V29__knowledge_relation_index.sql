ALTER TABLE knowledge_document ADD COLUMN relation_status VARCHAR(32) NOT NULL DEFAULT 'pending';
ALTER TABLE knowledge_document ADD COLUMN relation_failure_reason TEXT;
ALTER TABLE knowledge_document ADD COLUMN relation_original_id UUID;
