ALTER TABLE tool_call
    ADD COLUMN endpoint_request_id VARCHAR(64),
    ADD COLUMN endpoint_code VARCHAR(128),
    ADD COLUMN endpoint_outcome VARCHAR(16);
CREATE INDEX ix_tool_call_endpoint_request ON tool_call (endpoint_request_id);

ALTER TABLE permission_audit ADD COLUMN request_id VARCHAR(64);
CREATE INDEX ix_permission_audit_request ON permission_audit (request_id);
