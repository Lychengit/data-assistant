# 核对知识库来源时，事务从哪一步开始

[返回第七轮总览](research-followup.md) · [第六轮版本切换试验](research-citation-versions.md) · [两种组件怎样提供证据](research-source-batches.md)

**建议先查权限，调完检索组件后再用一条查询同时核对权限和本批来源。** 单纯给整段检索加事务，可能让第二次权限检查复用第一次的结果。把核查放到远程调用结束之后，可以缩短数据库占用时间，也能让全部来源按同一时点判定。

## 颠倒来源顺序，结果从两个版本变成零个

同组 A 为当前版、B 为待切换版，两项索引均已完成。令 PageIndex 替身交回两个版本各一条片段，以及同时依赖它们的一句判断。调用项目 [KnowledgeApi.search](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L54) 和 [KnowledgeVersioning.activateIfReady](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeVersioning.java#L13)。在指定位置由独立连接切换并提交或回滚。下表沿用入口无整轮事务的结构。

| 交错时机 | 片段顺序 | 返回原文 | 状态 | 组件判断 |
|---|---|---|---|---|
| 不切换 | A、B | A | partial | 去掉 |
| 核对第一条来源前已完成切换 | A、B | B | partial | 去掉 |
| 第一条查完再切换并提交 | A、B | A 和 B | success | 保留 |
| 第一条查完再切换并提交 | B、A | 无 | source_unavailable | 去掉 |
| 第一条查完切换，但回滚 | A、B | A | partial | 去掉 |

[写入端](../../knowledge-service/src/main/resources/mapper/KnowledgeVersionMapper.xml#L13)将旧版转历史、新版转生效放在同一次提交里。**数据库从未同时有两个当前版本。** 差异发生在[逐个读来源](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L98)时。正序先读到生效的 A，提交后又读到生效的 B。反序先查到尚未生效的 B，提交后才查已转历史的 A。两次判定都写进[本轮来源缓存](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L172)，检查判断时沿用。仅按资料组去重解决不了反序两条都丢掉的情况，也无法判断该保留哪一段。

## 整段加事务还会改变第二次核权

[第一次核权](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L73)在调用检索组件前，[第二次](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeApi.java#L87)在组件返回后。测试让另一连接在模拟远程调用期间把账号改为非活跃并提交。当前版本仍为 A。该场景与上面版本切换分别进行。

| 外层事务 | MyBatis 本地缓存 | 两次核权读到的结果 | 实际准备的 SQL 总数 | 检索返回 |
|---|---|---|---:|---|
| 无整轮事务 | SESSION 或 STATEMENT | 允许、拒绝 | 2 | 403，未查来源 |
| 读已提交 | SESSION | 允许、允许 | 3 | 仍交付 A |
| 读已提交 | STATEMENT | 允许、拒绝 | 2 | 403 |
| 可重复读 | SESSION | 允许、允许 | 3 | 仍交付 A |
| 可重复读 | STATEMENT | 允许、允许 | 4 | 仍交付 A |

计数只覆盖读取方检索过程，使用 JDBC 的 `prepareStatement` 计数，不含建表、切换和事后核对。得到 3 次时是一次权限查询加两次来源查询。得到 4 次时两次核权都发出了 SQL。

- **读已提交、会话级缓存。** 试验中两个相同的核权调用处于同一个 MyBatis 会话。第二次沿用已有结果。改成每条语句独立缓存后，能读到账号变化，但版本交错仍然会两条全过或全丢。参见 [MyBatis 的 localCacheScope](https://mybatis.org/mybatis-3/configuration.html#settings) 与 [MyBatis-Spring 的事务绑定](https://mybatis.org/spring/transactions.html)。
- **可重复读。** 即使强制每次重查，这个 H2 样本对同一账号的第二次读仍返回旧状态。版本试验的正序、反序都只保留 A。它能让这组数据前后一致，却把核权基准提前到了远程检索之前。[H2 本身区分可重复读、快照和串行化](https://h2database.com/html/advanced.html)，本例不能证明可重复读对所有表和新增行都适用。
- **当前无整轮事务。** 组件运行中停用账号，两种缓存配置都能拒绝。若第二次核权已经返回，才停用账号，后面的[来源查询](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L37)只查资料和库状态，样本仍交付 A。将核权与来源合查可把判定时点移到同一条语句，已经交付的内容无法撤回。打开原件时仍须按当时的用户权限复核。

这里的整轮事务是为检验拟议修法手动加入的对照。**不能据此认定现行服务在调用检索组件期间停用账号后仍会放行。** 也无需更改整个项目的缓存设置。项目的[通用 SqlMapper](../../common/persistence/src/main/java/com/djzy/assistant/common/persistence/mybatis/SqlMapper.java#L25)显式设为 STATEMENT，不能据此推断所有 Spring 注入的 Mapper 都是同一配置。

## 一次查询能否分清无权和没有来源

在内存中保留项目原 [allowed 条件](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L21)及[两种检索能力的有效版本条件](../../knowledge-service/src/main/resources/mapper/KnowledgeSearchMapper.xml#L28)，试组一条固定 MyBatis 查询。先取得当前用户能否使用该库和能力的布尔值，从这行向库和候选版本做左连接。库、编号和有效性条件写在连接条件内，保留没有匹配项时的授权标志。业务层按编号关联回输入证据，不能依赖数据库返回行的顺序。

| 输入 | 试验读到什么 | 建议处理 |
|---|---|---|
| 有权，只申请未生效的 B | 允许，来源为空 | 来源暂不可核实，不能据此说知识库里没有相关内容 |
| 有权，同时给 A、A、B | 允许，只有一个 A | 同一编号只核一次，片段和页码仍各自保留 |
| 当前版正在重建文档索引 | 文档核对为空，关系核对仍有 A | 按实际请求的能力判断 |
| 同一用户通过两条角色关系访问 | 128 份当前资料只返回 128 行 | 沿用 EXISTS 核权，不按角色数复制来源 |
| 账号停用，再查同一批 128 份 | 拒绝，来源为空 | 统一拒绝，无文件名和资料编号 |
| 中途切换提交后再做批量核对 | 允许，只有 B | 若组件判断依赖旧 A 也必须去掉。其他可验证片段可保留 |
| 切换回滚后再批量核对 | 允许，只有 A | 仍按 A 核对 |

同样的 1、8、32、128 份不同有效来源，逐份查文件名分别准备 1、8、32、128 条 SQL，候选方案各为 1 条。四组按名字排序后完全一致。比较仅覆盖来源读取，未把第一次核权和远程检索算进去。没有测数据库时延、网络吞吐或页面速度，不能把查询次数之比当成提速倍数。

**实现细节。** 本次默认 MyBatis 3.5.17 配置下，把 UUID 列表直接交给 `foreach` 时因缺少元素类型处理器而失败。改用项目已有的[字符串编号列表](../../knowledge-service/src/main/java/com/djzy/assistant/knowledge/KnowledgeTaskMapper.java#L49)和[逐项绑定后转 UUID](../../knowledge-service/src/main/resources/mapper/KnowledgeTaskMapper.xml#L252)后通过。继续由程序校验组件的来源格式。空候选单独核权，不生成空 IN 列表。若来源多到必须分批，让这些批次共享远程调用之后开启的短时一致快照。超出预算时标清未核对部分，不能静默忽略。

## 方案取舍

**统一做法，推荐。** 知识库服务在远程调用前做资格检查。组件返回后收齐正文、浏览过的文档、图谱关系和支持片段的资料号。批量查询一次取得权限、批准的版本、资料组与文件名。按同一结果核对正文和判断的全部依赖。普通查询若仍有同组多个生效版本，剔除冲突组并提示。跨版本比较由独立的明确请求触发。试验返回了授权标志、编号和名字，资料组冲突判定与各组件的完整组装还未接入。

**小范围做法。** 保留现有逐项读取，交付之前对实际采用的来源及依赖做最后一次统一复核。若发生变化，舍弃该次结果并提示重新查询。改动集中，但额外增加一次查询，反序全丢仍需要重新取证。只适合先阻止交付混合版本，对长来源列表的性能没有帮助。

**验证边界。** JDK 21、H2 2.3.232 PostgreSQL 模式、MyBatis 3.5.17、MyBatis-Spring 3.0.4、Spring 6.2.1。加载实际搜索、切换映射和 Java 方法，6 份源码内存编译的 20 个类与加载字节一致。使用 SqlSessionTemplate、Spring 事务管理器、独立写连接和合成角色、版本、PageIndex 响应。切换写入按项目方法手动提交或回滚。没有启动完整 Spring Boot 服务或真实检索组件。

本轮隔离 PostgreSQL 实例的启动与清理命令在执行前被自动审批拦截，未进行 PostgreSQL 复验。[PostgreSQL 18 文档](https://www.postgresql.org/docs/18/transaction-iso.html#XACT-READ-COMMITTED)明确说明读已提交下相邻两条普通查询可以看到不同提交。后续需在该库上复核正反序、回滚、撤权、超长来源列表及实际 Spring 会话配置。
