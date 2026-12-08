CREATE TABLE knowledge_library (
    code VARCHAR(64) PRIMARY KEY,
    name VARCHAR(128) NOT NULL,
    description TEXT NOT NULL DEFAULT '',
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    relation_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    document_enabled BOOLEAN NOT NULL DEFAULT FALSE,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE TABLE knowledge_library_role (
    library_code VARCHAR(64) NOT NULL REFERENCES knowledge_library(code),
    role_id BIGINT NOT NULL REFERENCES sys_role(id),
    PRIMARY KEY (library_code, role_id)
);
