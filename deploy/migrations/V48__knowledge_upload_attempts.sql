CREATE TABLE knowledge_upload_attempt (
    attempt_id UUID PRIMARY KEY,
    document_id UUID NOT NULL,
    library_code VARCHAR(64) NOT NULL,
    created_by VARCHAR(64) NOT NULL,
    storage_key TEXT NOT NULL UNIQUE,
    state VARCHAR(16) NOT NULL DEFAULT 'pending' CHECK (state IN ('pending','registered','rejected','cleaned')),
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX ix_knowledge_upload_attempt_retry ON knowledge_upload_attempt(updated_at, attempt_id)
    WHERE state='rejected';
