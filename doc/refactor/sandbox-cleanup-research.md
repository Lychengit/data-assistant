# 沙箱清理能力核查

核查日期：2026-12-02。本文记录项目使用的 AgentScope Java 2.0.3 源码和当前项目接线；不代表已实现崩溃恢复或已验证其他版本。

## 当前项目和框架的清理时机

- [项目脚本执行器](../../agent-service/web/src/main/java/com/djzy/assistant/agentweb/skill/SkillScriptRunner.java)先创建本地临时目录、写入附件，再直接创建独立沙箱，使用 Java `try-with-resources` 管理沙箱，并在 `finally` 中删除临时目录。它没有通过 `SandboxManager.release()` 管理该脚本沙箱。进程硬退出时这些 Java 清理代码不一定有机会执行。
- AgentScope 2.0.3 的 [`Sandbox`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/Sandbox.java) 区分 `stop()`（保存快照）和 `shutdown()`（销毁沙箱资源）。[`AbstractBaseSandbox.close()`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/AbstractBaseSandbox.java)先调用 `stop()`，即便停止时出错仍继续调用 `shutdown()`。
- 2.0.3 的 [`DockerSandbox.shutdown()`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/impl/docker/DockerSandbox.java)只处理框架拥有的容器：先尝试 `docker stop`，再尝试 `docker rm --force`；相关失败写日志。由用户管理的容器不由该方法销毁。[`DockerSandboxClient.delete()`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/impl/docker/DockerSandboxClient.java)是空实现，注释说明清理由 `shutdown()` 完成。
- [`SandboxManager.release()`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/SandboxManager.java)在释放框架管理的沙箱时调用 `shutdown()`；这不意味着它管理项目脚本执行器直接创建的独立沙箱。
- `DockerSandbox` 用 `docker run -d --name ...` 启动以空闲 shell 循环为主进程的容器，再通过 `docker exec` 运行命令；默认构造的命令未添加 `--rm`。`exec` 超时时，该实现强制终止宿主侧 `docker exec` 进程并抛出 `ExecTimeoutException`；不能仅据此声称容器或容器内进程已被 Docker 自动停止。正常 Java 清理路径和硬退出的效果不同。

## 框架提供的扩展点

- [`DockerFilesystemSpec.additionalRunArgs(...)`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/impl/docker/DockerFilesystemSpec.java)和 [`DockerSandboxClientOptions.additionalRunArgs(...)`](https://github.com/agentscope-ai/agentscope-java/blob/v2.0.3/agentscope-harness/src/main/java/io/agentscope/harness/agent/sandbox/impl/docker/DockerSandboxClientOptions.java)允许向 `docker run` 添加参数；`DockerSandboxClient.create()` 将参数放入状态，`DockerSandbox` 创建容器时使用这些参数。这是源码核查，尚未在本项目注入标签或其他参数并做崩溃验收。
- `DockerFilesystemSpec.client(...)` 支持注入 `SandboxClient`。是否通过该接口实现崩溃清理、如何识别容器归属及与现有两条沙箱路径的兼容性，尚未实测，不能仅凭存在接口认定问题已解决。
- 框架容器主进程是独立的空闲循环；即便 Docker 配置了容器退出后自动删除，也不能由该配置本身推断 Agent 进程退出会让容器同步退出。具体 Docker 行为及备选清理机制应结合官方资料与故障实测核查。

## 项目已观察到的故障

[任务台账](TASKS.md)记录了一次真实进程故障：脚本在独立容器内运行时终止测试 Agent，约 3 秒后脚本容器仍运行，该轮 Agent 的另一个容器在约 47 秒后仍存在；本地脚本暂存目录也残留。测试容器和暂存目录已人工清理。该观察只覆盖本次环境和故障时点，未测量容器最终是否自动退出。

## Docker 原有能力与本机验证

- Docker 的 [`docker run --rm`](https://docs.docker.com/reference/cli/docker/container/run/) 在**容器退出后**自动删除容器及关联匿名卷。它本身不会因发起容器的 Java 进程消失而停止容器。宿主机上的脚本暂存目录也不属于这一自动删除范围。
- [`docker exec`](https://docs.docker.com/reference/cli/docker/container/exec/) 在已有容器内运行命令；执行的命令结束与容器主进程退出不是同一个事件。AgentScope 目前用空闲循环作为容器主进程，因此只添加 `--rm` 不能据此认定可回收硬退出后的运行中容器。
- 本机 Docker Server 27.0.3 做了独立最小实验：带 `--rm` 的容器主进程运行 `sleep 12`；其中的 `docker exec true` 结束后，检查确认容器仍在运行；主进程结束后，检查确认容器已删除。实验容器已清理。该实验验证 Docker 的基本语义，**并非**在项目中配置 `--rm` 后再模拟 Agent 崩溃的端到端验证。
- [`docker container ls`](https://docs.docker.com/reference/cli/docker/container/ls/) 支持按标签筛选；[`docker container prune`](https://docs.docker.com/reference/cli/docker/container/prune/) 可按标签和 `until` 筛选，但仅清理**已停止**的容器，不能直接清理仍在运行的孤儿容器。`until` 基于容器创建时间，不能当作任务完成时间或最近活跃时间。

## 结论与未决问题

已验证当前正常释放依赖 AgentScope 和项目进程执行清理代码；一次硬退出实测中，脚本容器、该轮 Agent 的工作区容器以及本地暂存目录均出现残留。现有证据没有证明 AgentScope 2.0.3 或 Docker 会在这种硬退出后自动安全回收它们。`--rm`、标签和停止容器清理是现有工具，但分别只能解决上述条件下的一部分问题。

**处理状态：暂缓。** 根据用户决定，该问题暂不处理，不纳入当前主线；这不表示问题已解决。如后续处理，需分别调查两类容器与本地暂存目录的归属和生命周期，并验证多节点、不同 Docker daemon、长任务、节点故障和 Docker 不可达等情况下如何避免误删正在使用的资源。标签或创建时间本身不能证明任务已经失效；目前没有确定实现方案，也未修改执行器核心逻辑，涉及核心逻辑改动须先经用户确认。
