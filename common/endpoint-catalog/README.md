# 接口目录公共模块

业务接口服务依赖 `common-endpoint-catalog`，在接口方法上声明 `@AgentEndpoint`，DTO 字段使用 `@AgentField` 等注解。请求与响应类型从方法签名推断，例如 `ApiEnvelope<Args>` 和 `ResponseEntity<Report>`。服务启动时扫描 Spring 路由，生成内存目录，并为新编码建立授权主体；不会自动授予角色或技能。

接入服务需参考 `InterfaceDoctorConfig` 显式创建 `RegisteredRouteCatalog`，传入 Spring 路由映射、`JdbcTemplate`、业务接口验签前缀和 `spring.application.name`，并导入 `InternalCatalogController`。为业务接口、`/_assistant-internal/endpoint-summaries` 和 `/_assistant-internal/endpoint-details/{code}` 配置服务间验签。服务密钥和过滤器由接入方配置。

网关按服务缓存目录、按编码查找，接口启停和授权由数据库实时判断。医生服务收到请求时核对网关传来的元数据版本，版本不一致就拒绝执行。

### 响应字段选择

在请求 DTO 的 `List<String>` 字段上声明 `@AgentResultFields`，在允许选择的响应 DTO 字段上标注 `@AgentField(selectable = true)`。接口详情会列出可传的 JSON 路径和说明。Spring MVC 在执行业务前校验路径，在业务方法返回 DTO 后按路径输出。省略选列参数时使用原接口的默认响应。

- 以 JSON 字段名表达路径，例如 `rows.doctor.name`。路径经过数组时对每一项应用同样的选择，保留数组的层级和顺序。
- 类型明确的 `Map<String, DTO>` 可用目录中的路径 `groups.*.value` 选择所有键对应的 `value` 字段。结构未声明的 JSON 可以显式开放整个字段。
- `relativeTo = "rows"` 让请求可以使用行内短路径。 `always = {"provenance", "truncated"}` 声明显式选择时仍应保留的路径，以响应根对象为起点。
- 口径、来源和分页字段由接口按需设为必返。自动选列不修改业务筛选、聚合或权限。对于成功的 JSON 响应，已序列化的空值和空数组继续保留。

接入示例见 [DoctorPerformanceApi](../../interface-doctor/src/main/java/com/djzy/assistant/iface/doctor/web/DoctorPerformanceApi.java)。

### 写接口的二次确认

`@AgentEndpoint` 的 `confirmation` 默认为 `ConfirmationPolicy.DEFAULT`，读接口直接执行，写接口弹出确认卡。需要免二次确认的写接口同时声明 `sideEffect = ApiKind.WRITE` 和 `confirmation = ConfirmationPolicy.NONE`。网关仍复核当前授权，按写请求只发送一次，并沿用后台写入跟踪和审计。

业务服务、网关和 Agent 在同一维护窗口发布。确认策略变更会产生新的元数据版本。
