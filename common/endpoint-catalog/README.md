# 接口目录公共模块

业务接口服务依赖 `common-endpoint-catalog`，在接口方法上声明 `@AgentEndpoint`，DTO 字段使用 `@AgentField` 等注解。服务启动时扫描 Spring 路由，生成内存目录，并为新编码建立授权主体；不会自动授予角色或技能。

接入服务需参考 `InterfaceDoctorConfig` 显式创建 `RegisteredRouteCatalog`，传入 Spring 路由映射、`JdbcTemplate`、业务接口验签前缀和 `spring.application.name`，并导入 `InternalCatalogController`。同一前缀必须用于业务请求验签；固定内部目录 `/_assistant-internal/endpoints` 也必须单独配置服务间验签。模块不自动配置服务密钥或验签过滤器。

网关按服务缓存目录、按编码查找；接口启停和授权由数据库实时判断。目录版本不一致时现有调用链拒绝执行，滚动发布跨版本行为尚需实际验证。
