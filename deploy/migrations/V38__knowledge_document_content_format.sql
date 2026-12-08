ALTER TABLE knowledge_document ADD COLUMN content_format VARCHAR(16) GENERATED ALWAYS AS (
    CASE
        WHEN lower(file_name) LIKE '%.pdf' THEN 'pdf'
        WHEN lower(file_name) LIKE '%.xmind' THEN 'xmind'
        WHEN lower(file_name) LIKE '%.md' OR lower(file_name) LIKE '%.markdown' THEN 'markdown'
    END
) STORED;

-- Retain the duplicate outcome until the replacement indexing attempt finishes,
-- so cleanup can still find its component record.
ALTER TABLE knowledge_document ADD COLUMN relation_retry_requested BOOLEAN NOT NULL DEFAULT FALSE;
