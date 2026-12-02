-- 为现有授权行增加代码声明的稳定业务标识，不改动内部主键或现有授权。
-- 尚未自动发现的历史行保持 NULL，不能由路径猜测其业务身份。
ALTER TABLE sys_api ADD COLUMN endpoint_code VARCHAR(128);

UPDATE sys_api SET endpoint_code = 'doctor.performance'
 WHERE service = 'interface-doctor' AND upper(http_method) = 'POST' AND http_path = '/doctor/performance';
UPDATE sys_api SET endpoint_code = 'doctor.list'
 WHERE service = 'interface-doctor' AND upper(http_method) = 'POST' AND http_path = '/doctor/list';
UPDATE sys_api SET endpoint_code = 'doctor.export.upload'
 WHERE service = 'interface-doctor' AND upper(http_method) = 'POST' AND http_path = '/doctor/export/upload';

CREATE UNIQUE INDEX uk_sys_api_endpoint_code ON sys_api (endpoint_code) WHERE endpoint_code IS NOT NULL;
ALTER TABLE sys_api ADD CONSTRAINT ck_sys_api_endpoint_code
    CHECK (endpoint_code IS NULL OR endpoint_code ~ '^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$');
COMMENT ON COLUMN sys_api.endpoint_code IS '业务接口稳定编码；由接口代码声明，NULL 表示尚未迁移';
