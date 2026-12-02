# AgentScope 2.1 持久会话验证

独立 Maven 工程，不加入项目 reactor，也不改变生产依赖。测试会自动建 AgentScope 表并写入带随机命名空间的数据，**只应连接专用测试数据库**；不会自动删除测试数据。

PowerShell 示例：

```powershell
$env:AGENTSCOPE_POC_JDBC_URL = 'jdbc:postgresql://127.0.0.1:55439/postgres'
$env:AGENTSCOPE_POC_DB_USER = 'poc_user'
$env:AGENTSCOPE_POC_DB_PASSWORD = ''
mvn test
```

未设置 JDBC URL 时测试会跳过，跳过不代表验证通过。`SharedSessionTest` 在两个独立 JVM 中提交相同的持久化命令、验证去重与租约隔离；`RealHitlTest` 在单 JVM 中验证真实工具挂起、重建会话、确认和双实例并发确认。两组测试均使用真实 PostgreSQL，验证范围不包含网关授权、跨 JVM 实际 HITL、外部写入幂等或崩溃故障注入。
