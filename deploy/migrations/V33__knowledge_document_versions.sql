ALTER TABLE knowledge_document ADD COLUMN document_group_id UUID;
ALTER TABLE knowledge_document ADD COLUMN version_no INTEGER NOT NULL DEFAULT 1 CHECK (version_no > 0);
ALTER TABLE knowledge_document ADD COLUMN version_state VARCHAR(16) NOT NULL DEFAULT 'active'
    CHECK (version_state IN ('active', 'staged', 'historical'));
UPDATE knowledge_document SET document_group_id=id;
ALTER TABLE knowledge_document ALTER COLUMN document_group_id SET NOT NULL;
CREATE UNIQUE INDEX idx_knowledge_document_group_version ON knowledge_document(document_group_id,version_no);
CREATE UNIQUE INDEX idx_knowledge_document_group_active ON knowledge_document(document_group_id)
    WHERE version_state='active' AND deletion_state='active';
CREATE UNIQUE INDEX idx_knowledge_document_group_staged ON knowledge_document(document_group_id)
    WHERE version_state='staged' AND deletion_state='active';
