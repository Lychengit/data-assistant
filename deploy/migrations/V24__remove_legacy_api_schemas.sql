-- 接口描述和契约来自服务代码元数据，数据库只保留授权主体。
ALTER TABLE sys_api DROP COLUMN IF EXISTS param_schema;
ALTER TABLE sys_api DROP COLUMN IF EXISTS result_schema;
ALTER TABLE sys_api DROP COLUMN IF EXISTS scenario;
