ALTER TABLE knowledge_library ADD COLUMN revision BIGINT NOT NULL DEFAULT 1;
ALTER TABLE knowledge_library ADD COLUMN lifecycle VARCHAR(24) NOT NULL DEFAULT 'active'
    CHECK (lifecycle IN ('active','archived','deleting','delete_failed','deleted'));
ALTER TABLE knowledge_library ADD COLUMN deletion_requested_by VARCHAR(128);
CREATE INDEX knowledge_library_cleanup ON knowledge_library (code) WHERE lifecycle='deleting';

ALTER TABLE knowledge_directory_source ADD COLUMN removed BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE sys_skill ADD COLUMN lifecycle_revision BIGINT NOT NULL DEFAULT 1;
