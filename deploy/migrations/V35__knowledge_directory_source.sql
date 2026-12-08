CREATE TABLE knowledge_directory_source (
    id UUID PRIMARY KEY,
    library_code VARCHAR(64) NOT NULL REFERENCES knowledge_library(code),
    name VARCHAR(128) NOT NULL,
    root_path TEXT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    revision BIGINT NOT NULL DEFAULT 1,
    created_by VARCHAR(64) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX idx_knowledge_directory_source_library ON knowledge_directory_source(library_code,created_at);
ALTER TABLE knowledge_document ADD COLUMN directory_source_id UUID REFERENCES knowledge_directory_source(id);
ALTER TABLE knowledge_document ADD COLUMN directory_root_path TEXT;
ALTER TABLE knowledge_document ADD COLUMN directory_relative_path TEXT;
ALTER TABLE knowledge_document ADD COLUMN directory_modified_millis BIGINT;
