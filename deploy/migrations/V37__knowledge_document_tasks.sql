-- Execution state belongs to tasks; document rows remain the source of file and index results.
CREATE TABLE knowledge_document_task (
    id BIGSERIAL PRIMARY KEY,
    document_id UUID NOT NULL REFERENCES knowledge_document(id),
    kind VARCHAR(64) NOT NULL CHECK (kind ~ '^[a-z][a-z0-9_.-]{0,63}$'),
    state VARCHAR(16) NOT NULL DEFAULT 'queued' CHECK (state IN ('queued', 'running', 'reconcile', 'succeeded', 'failed', 'cancelled')),
    execution_id UUID,
    worker_id VARCHAR(128),
    attempt INTEGER NOT NULL DEFAULT 0 CHECK (attempt >= 0),
    requested_by VARCHAR(128),
    detail JSONB NOT NULL DEFAULT '{}'::jsonb,
    error_message TEXT,
    created_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    started_at TIMESTAMPTZ,
    updated_at TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    finished_at TIMESTAMPTZ,
    CHECK (state NOT IN ('running', 'reconcile') OR (execution_id IS NOT NULL AND worker_id IS NOT NULL))
);

-- A reconciliation keeps ownership of the document until the external outcome is known.
CREATE UNIQUE INDEX knowledge_task_one_active_per_document
    ON knowledge_document_task(document_id) WHERE state IN ('running', 'reconcile');
CREATE INDEX knowledge_task_queued ON knowledge_document_task(kind, id) WHERE state='queued';
CREATE INDEX knowledge_task_document_order ON knowledge_document_task(document_id, id) WHERE state IN ('queued', 'running', 'reconcile');
CREATE INDEX knowledge_task_running_updated ON knowledge_document_task(updated_at, id) WHERE state='running';

-- Existing stored XMind files are brought into the same task queue as new uploads.
INSERT INTO knowledge_document_task(document_id, kind, requested_by)
SELECT id, 'parse', created_by FROM knowledge_document
 WHERE lower(file_name) LIKE '%.xmind' AND status='stored' AND deletion_state='active'
   AND reprocess_state='idle' AND version_state IN ('active','staged');
