-- 仅在写确认挂起期间保存核验后的候选件，不保存脚本、原始数据、条件或摘要。
CREATE TABLE agent_analysis_export (
    prompt_id varchar(64) PRIMARY KEY,
    owner_id bigint NOT NULL,
    session_id text NOT NULL,
    reference text NOT NULL,
    versions text NOT NULL,
    content bytea NOT NULL,
    expires_at timestamptz NOT NULL
);
CREATE INDEX agent_analysis_export_expiry ON agent_analysis_export(expires_at);
