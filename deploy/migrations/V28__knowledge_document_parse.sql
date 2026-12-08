ALTER TABLE knowledge_document ADD COLUMN parsed_storage_key TEXT;
ALTER TABLE knowledge_document ADD COLUMN failure_reason TEXT;
CREATE INDEX idx_knowledge_document_parse_pending ON knowledge_document(created_at) WHERE status = 'stored';
