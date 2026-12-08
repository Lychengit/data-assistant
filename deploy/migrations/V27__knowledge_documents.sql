CREATE TABLE knowledge_document (
    id UUID PRIMARY KEY,
    library_code VARCHAR(64) NOT NULL REFERENCES knowledge_library(code),
    file_name VARCHAR(255) NOT NULL,
    size_bytes BIGINT NOT NULL CHECK (size_bytes > 0),
    storage_key TEXT NOT NULL UNIQUE,
    status VARCHAR(32) NOT NULL DEFAULT 'stored',
    created_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_knowledge_document_library ON knowledge_document(library_code, created_at DESC);
