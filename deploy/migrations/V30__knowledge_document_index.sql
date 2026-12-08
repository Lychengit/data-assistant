ALTER TABLE knowledge_document ADD COLUMN document_index_status VARCHAR(32) NOT NULL DEFAULT 'pending';
ALTER TABLE knowledge_document ADD COLUMN document_index_failure_reason TEXT;
ALTER TABLE knowledge_document ADD COLUMN pageindex_id VARCHAR(64);
