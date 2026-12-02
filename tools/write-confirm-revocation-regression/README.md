# 写确认期间撤权的真实服务回归

`run.cjs` 是显式执行的真实模型验收，不属于默认单元测试。脚本在本地演示环境中创建随机临时用户和角色，授权演示写接口，让真实模型发起写调用并等待确认；随后撤权，模拟用户批准，检查请求在哪一层停止、业务接口是否有访问审计、指定测试工件是否产生，以及网关确认凭据是否被消费。

脚本分别验证同实例和跨实例恢复。不同实例应确实是两个独立的 Agent 进程且共享 PostgreSQL、Redis；仅仅配置两个指向同一进程的地址不构成跨实例验收。同实例需要观察到网关拒绝；跨实例可能在重新加载的工具清单中找不到原工具，也可能由网关拒绝，脚本会分别报告。模型若没有发起写调用或确认卡，测试为无法判定，不能当成通过。

## 环境与运行

仅在本地隔离测试环境执行。需要当前代码版本的管理服务、网关、业务接口、两个 Agent 实例、PostgreSQL、Redis 和可用的真实模型；演示账号 `alice` 和已启用的 `doctor.export.upload` 接口必须存在。两个 Agent 和管理、网关须使用同一数据库。Node.js 需支持内置 `fetch`（Node 18 及以上），本机需要 `psql`。本测试调用模型，可能产生费用。

通过环境变量传入凭据，不要将真实凭据写入仓库。脚本会复制 `alice` 的密码哈希给临时用户，因此 `TEST_USER_PASSWORD` 应为 `alice` 的当前密码。PowerShell 示例：

```powershell
$env:CONFIRM_REVOCATION_REGRESSION = 'YES'
$env:TEST_ADMIN_PASSWORD = '<本地测试管理员密码>'
$env:TEST_USER_PASSWORD = '<本地测试 alice 密码>'
$env:PGPASSWORD = '<本地测试数据库密码>'
$env:PGHOST = '127.0.0.1'
$env:PGPORT = '5432'
$env:PGUSER = 'postgres'
$env:PGDATABASE = 'doctor_assistant'
$env:TEST_PSQL = '<psql.exe 的完整路径>'
# 默认地址分别为 8081、18081、8082；按实际独立测试实例调整。
$env:TEST_AGENT_A_URL = 'http://127.0.0.1:8081'
$env:TEST_AGENT_B_URL = 'http://127.0.0.1:18081'
$env:TEST_MANAGEMENT_URL = 'http://127.0.0.1:8082'
node tools/write-confirm-revocation-regression/run.cjs
```

正常结束或捕获异常时，脚本清理其创建的账号、角色、授权、确认凭据及会话状态；管理审计、权限审计及服务事件日志按项目现有策略保留。若发生异常执行并产生了测试工件，脚本会报告失败，不自动删除工件，便于核查；若进程被强制中断或数据库不可用，也需人工检查清理情况。全部场景通过时退出码为 0；失败或无法判定时为非零。
