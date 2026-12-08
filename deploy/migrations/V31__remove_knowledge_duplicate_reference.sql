-- Duplicate content has no index of its own and must not reference another document.
ALTER TABLE knowledge_document DROP COLUMN relation_original_id;
