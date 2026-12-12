# 接口目录公共模块

业务接口服务依赖 `common-endpoint-catalog`，在接口方法上声明 `@AgentEndpoint`，DTO 字段使用 `@AgentField` 等注解。服务启动时扫描 Spring 路由，生成内存目录，并为新编码建立授权主体；不会自动授予角色或技能。

接入服务需参考 `InterfaceDoctorConfig` 显式创建 `RegisteredRouteCatalog`，传入 Spring 路由映射、`JdbcTemplate`、业务接口验签前缀和 `spring.application.name`，并导入 `InternalCatalogController`。为业务接口、`/_assistant-internal/endpoint-summaries` 和 `/_assistant-internal/endpoint-details/{code}` 配置服务间验签。服务密钥和过滤器由接入方配置。

网关按服务缓存目录、按编码查找，接口启停和授权由数据库实时判断。医生服务收到请求时核对网关传来的元数据版本，版本不一致就拒绝执行。

### 写接口的二次确认

`@AgentEndpoint` 的 `confirmation` 默认为 `ConfirmationPolicy.DEFAULT`，读接口直接执行，写接口弹出确认卡。需要免二次确认的写接口同时声明 `sideEffect = ApiKind.WRITE` 和 `confirmation = ConfirmationPolicy.NONE`。网关仍复核当前授权，按写请求只发送一次，并沿用后台写入跟踪和审计。

业务服务、网关和 Agent 在同一维护窗口发布。确认策略变更会产生新的元数据版本。
