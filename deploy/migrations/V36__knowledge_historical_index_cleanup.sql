ALTER TABLE knowledge_document ADD COLUMN historical_index_cleanup_state VARCHAR(16) NOT NULL DEFAULT 'none'
    CHECK (historical_index_cleanup_state IN ('none','pending','failed','done'));
ALTER TABLE knowledge_document ADD COLUMN historical_index_cleanup_error TEXT;
ALTER TABLE knowledge_document ADD COLUMN historical_index_retry_at TIMESTAMPTZ;
UPDATE knowledge_document SET historical_index_cleanup_state='pending'
 WHERE version_state='historical' AND deletion_state='active'
   AND ((lower(file_name) LIKE '%.xmind' AND relation_status='indexed')
     OR (lower(file_name) LIKE '%.pdf' AND document_index_status='indexed'));
