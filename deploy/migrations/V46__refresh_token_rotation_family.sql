-- 每次登录以首个凭据的摘要标识同一次登录，刷新后的凭据沿用该标识。
-- 旧数据没有前后代关系，既有记录各自作为下一次轮换的根。
ALTER TABLE refresh_token ADD COLUMN family_hash VARCHAR(64);
CREATE INDEX ix_refresh_token_family ON refresh_token(family_hash) WHERE revoked_at IS NULL;
