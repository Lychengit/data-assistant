-- 只保存附件标识、对象位置与上传状态，不保存业务数据或模型脚本。
CREATE TABLE report_upload_batch (
    batch_id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    state text NOT NULL CHECK (state IN ('active','cleaning','published')),
    lease_until timestamptz NOT NULL,
    next_recovery_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    recovery_owner uuid,
    recovery_until timestamptz,
    recovery_generation bigint NOT NULL DEFAULT 0,
    claimed_generation bigint,
    caller_returned boolean NOT NULL DEFAULT false,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX report_upload_batch_expired ON report_upload_batch(lease_until) WHERE state='active';
CREATE INDEX report_upload_batch_recovery ON report_upload_batch(next_recovery_at) WHERE state='cleaning';
CREATE INDEX report_upload_batch_published ON report_upload_batch(created_at) WHERE state='published';

CREATE TABLE report_upload_item (
    batch_id bigint NOT NULL REFERENCES report_upload_batch(batch_id) ON DELETE CASCADE,
    artifact_id varchar(64) NOT NULL,
    locator text NOT NULL UNIQUE,
    owner_marker varchar(64) NOT NULL,
    multipart_upload_id text,
    state text NOT NULL CHECK (state IN ('reserved','attempting','confirmed','conflict','cleaned')),
    PRIMARY KEY (batch_id,artifact_id)
);
CREATE INDEX report_upload_item_cleanup ON report_upload_item(batch_id,state);

ALTER TABLE artifact ADD COLUMN upload_batch_id bigint REFERENCES report_upload_batch(batch_id);
CREATE INDEX artifact_upload_batch ON artifact(upload_batch_id) WHERE upload_batch_id IS NOT NULL;
