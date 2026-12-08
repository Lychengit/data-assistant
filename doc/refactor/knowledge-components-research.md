# PageIndex 与 LightRAG 接入能力调查

调查日期：2026-12-02。本文仅记录官方资料核查，不表示已经安装、集成或在本项目验证；版本以核查时 GitHub 最新 release 的标签为准。所述特性应在拟采用的确切版本中复验。

## PageIndex

- [v0.8.3 release](https://github.com/VectifyAI/PageIndex/releases/tag/v0.8.3)；[许可证为 MIT](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/LICENSE)。
- [v0.8.3 官方说明](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/README.md)将它描述为文档树索引加模型推理检索，Python SDK 提供 `submit_document`、`get_document_structure`、`get_page_content`、`chat` 和来源解析等示例。本地模式文档说明面向**文本型 PDF**，本地引用为页级；不能据此认为 XMind 可直接输入，或默认获得 XMind 节点级来源。
- 相同说明区分本地与 Cloud：本地索引默认在 `./.pageindex`，可设置 `storage_path`；Cloud 在供应商侧保存索引，覆盖扫描和图像丰富资料并提供区域引用。要满足跨节点/统一存储需求，不能把默认本地目录当作共享事实来源；工作目录、索引导出和重新加载能力需针对候选版本实测。使用 Cloud 或外部模型意味着有关内容需要发往供应方，需结合实际部署选择。
- 模型配置使用 LiteLLM 命名并支持多提供商，索引和查询模型可分开配置；针对本项目的模型提供商、中文 PDF、精确页码、费用和响应时间尚未验证。
- 本地 SDK 官方示例仅明确文本型 PDF；是否存在适用于 Markdown 的其他入口或旧版接口、与当前 SDK 兼容性以及如何使用原始 XMind 结构，均未验证，不承诺格式可直接接入。XMind 结构索引不必先假设由 PageIndex 承担。

### PDF 页内图片识别（H-18）

2026-12-07 按用户决定暂缓。以下记录当前代码限制和已查证的现有方案，供后续按实际需要验证。

**当前限制。** 项目锁定 PageIndex 0.8.3 并使用本地 SDK。导入提取 PDF 的文字层，全文件提取不到文字时会报错。现有查询读取 PageIndex 返回的 Markdown 文本，换成支持图片输入的模型也不会自动把原 PDF 页面传给它。图片中的文字、流程图分支和箭头因而尚不可用。PDF 内嵌的独立附件需按附件格式提取及解析，本项仅讨论 PDF 页面内的图片。 [本地导入源码](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/local_api.py#L143-L161) · [SDK 图片接口](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/client.py#L1064-L1124) · [项目检索适配](../../pageindex-service/app.py#L282)

| 场景 | 已查证的做法 |
| --- | --- |
| 可以用标题或正文定位相关页，需要理解流程图、箭头或分支 | 先检索相关页，再给视觉模型看页面图像。PageIndex 官方示例演示 Page Search 找相关页、视觉模型看图并按原页码引用。在数据助手本地部署中，候选路径是保留本地 PageIndex 文本检索，自行从授权原 PDF 渲染命中页并按需读取，复用视觉查看的做法。 [PageIndex 官方示例](https://github.com/VectifyAI/PageIndex/blob/main/cookbook/vectorless-rag.ipynb) |
| 所问词语只出现在图中，或 PDF 是扫描件 | 后台先识别文字并建立检索入口。OCRmyPDF 可向适用的扫描件添加可搜索文字层，再提交本地 PageIndex。图中箭头和流程关系仍需基于原图核对。 [OCRmyPDF](https://github.com/ocrmypdf/OCRmyPDF) |
| 资料包含大量图、表格及复杂排版 | 使用 MinerU 等解析器提取正文、图块和位置，保留原页码。检索命中后只读取有关图块。具体识别质量和解析产物如何接入当前索引仍待验证。 [MinerU](https://github.com/opendatalab/MinerU) |
| 使用 PageIndex 托管视觉索引 | PageIndex Cloud 支持视觉处理扫描件和图文 PDF，索引在云端运行和保存。 [PageIndex Cloud 官方说明](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/README.md#pageindex-cloud) |

**恢复时的验证方法。** 分别用真实流程图 PDF 验证「能定位章节后读懂图」及「靠图中文字搜到页面」。第一类优先验证命中页按需视觉读取，第二类验证 OCR 或图块文字索引。记录召回、图中关系识别、响应耗时与模型调用量，核对可授权访问的原 PDF URL 和原件页码。当前项目尚未接入或实测这些方案。

## LightRAG

- [v1.5.8 release](https://github.com/HKUDS/LightRAG/releases/tag/v1.5.8)；[MIT 许可证](https://github.com/HKUDS/LightRAG/blob/v1.5.8/LICENSE)。[官方说明](https://github.com/HKUDS/LightRAG/blob/v1.5.8/README.md)描述知识图谱和向量结合、文档删除和引用功能，建议项目集成优先考虑 REST 服务；Python SDK 的部分功能可能不经 REST 暴露。
- [API Server 文档](https://github.com/HKUDS/LightRAG/blob/v1.5.8/docs/LightRAG-API-Server.md)说明 `/query` 与 `/query/stream` 的引用默认只含 `reference_id` 和 `file_path`；设置 `include_references` 和 `include_chunk_content` 可包含分块文本。尚未证明其能原生提供当前项目所需 XMind 画布/节点 ID、PDF 页码或逐关系的可靠证据映射；这些需要以样本和 API 实测。
- 框架需要 KV、向量、图和文档状态四类存储。官方说明默认本地内存加文件持久化只适合小规模测试；可用 PostgreSQL 覆盖四类，其中 `PGTableGraphStorage` 使用普通表、PostgreSQL 14+，不需要 Apache AGE；旧的 `PGGraphStorage` 依赖 AGE 且在 v1.5.8 文档标记废弃。向量层采用 `PGVectorStorage`，项目已有 PostgreSQL 是否安装适配的 pgvector、扩展权限和性能尚未检查。Neo4j 是可选图后端，不是必需前提。[存储配置](https://github.com/HKUDS/LightRAG/blob/v1.5.8/docs/LightRAG-API-Server.md#storage-types-supported)。
- 官方文档对多个独立 LightRAG 实例明确要求不同 workspace，否则可能发生数据混乱或损坏；工作区如何映射到各存储实现也各有区别。**不能假设多个独立副本共用同一 workspace 就安全**，也不能把 workspace 当成已经验证的应用用户授权。单服务试验、多节点容灾与跨用户文档授权需另行设计和验收。[实例及隔离说明](https://github.com/HKUDS/LightRAG/blob/v1.5.8/docs/LightRAG-API-Server.md#starting-multiple-lightrag-instances)。
- [官方 README 安全提示](https://github.com/HKUDS/LightRAG/blob/v1.5.8/README.md)指出服务默认监听所有接口、认证默认关闭；应先核查实际版本并在可信网络启用服务认证，不能直接作为公开服务暴露。
- 支持 OpenAI 兼容模型接入、分角色模型设置和独立 embedding；官方提醒索引与查询应使用相同 embedding 模型，切换模型或维度需要重建向量。相关来源：[模型及存储说明](https://github.com/HKUDS/LightRAG/blob/v1.5.8/README.md)、[服务配置](https://github.com/HKUDS/LightRAG/blob/v1.5.8/docs/LightRAG-API-Server.md)。删除文档会触发相关图谱重建是官方描述，原始结构/关系溯源、重复导入和删除一致性未在本项目验证。

## 明确的未验证项

未在本机安装或运行两个组件，未发送用户资料给外部服务；未测试中文召回、页码或 XMind 节点回链、跨文档关系正确性、模型兼容性、权限撤销、跨实例安全、失败恢复、索引更新/删除一致性、资源消耗和费用。组件版本可用不等于两者的文件格式、索引或引用能直接串接；应先用少量真实资料和问题做端到端验证。

## 一套组件支持动态多知识库：源码调查（2026-12-02）

需求是共享一套 PageIndex 和一套 LightRAG 软件服务，由多个动态创建的知识库各自使用独立资料和索引；不同用户仅能检索有权访问的知识库。此处“一套服务”和 Python 进程内部创建多个客户端或对象不是同一个概念。

**PageIndex 本地存储初步实测（2026-12-02）**：在隔离的 Docker Python 环境直接加载官方 v0.8.3 的 `local_store.py`，为两个知识库分别创建 `DocStore` 和不同目录，使用合成内容写入文档树及页面。写入进程退出后由另一个 Python 进程读取：各库能读回自己的标记；互相用对方的文档 ID 读取树均返回空；各自列表只包含自己的文档。本次验证通过，但仅覆盖底层本地目录和存储接口，**不是**真实 PDF 解析、完整 SDK 检索、用户授权、整个容器重启或共享存储多节点验证；路径隔离也不能替代应用权限。临时数据仅用于测试。

**PageIndex SDK 双库 PDF 索引写入实测（2026-12-03）**：使用官方 `pageindex` 0.8.3 本地 SDK，在同一 Python 进程为两个不同存储目录创建 `PageIndexClient`，生成并分别导入两份包含不同标记和书签的两页测试 PDF。测试适配仅将 SDK 的索引入口切换为框架自带 `page_index_flash(summary=False, optimize=False)`，实际调用框架的 PDF 结构抽取及 SDK 的文本提取、存储、文档 ID 生成；禁用模型摘要与优化，未调用外部模型。两份文档写入成功并取得不同 ID。此项不验证默认启用模型摘要/优化的索引效果或权限；独立进程读取和跨库访问结果另记。

**PageIndex SDK 跨进程读取及隔离实测（2026-12-03）**：上述索引写入进程退出后，另起 Python 进程重新创建两个分别指向原存储目录的 SDK 客户端；各自列表仅有自己的 PDF，可读取自己两页的结构及第 2 页文本。使用对方文档 ID 调用元信息、结构或页面读取接口，均报文档不存在。最初测试预期两页样本的书签标题一定出现在索引树中而失败；实际框架将本样本回退为 `Page 1`、`Page 2`，改为检查实际页码后通过。不能据此声称书签或章节定位对所有 PDF 均准确，也不能将“对象按不同路径访问”的结果当成用户角色授权。

**PageIndex SDK 单库删除隔离实测（2026-12-03）**：另起 Python 进程使用两个目录客户端，删除 alpha 库自身 PDF 后，该库无法再读取该文档，beta 库的 PDF 和第 2 页文本仍可读；在 alpha 客户端以 beta 文档 ID 调用删除，返回文档不存在，beta 文档仍存在。该验证是顺序操作和本地目录隔离，不覆盖并发删除、共享文件系统、角色撤权或云服务。

**PageIndex SDK 动态新建隔离实测（2026-12-03）**：在已创建 beta 库客户端的同一 Python 进程中，新建指向独立目录的 gamma 库客户端，导入第三份合成 PDF；两个库的文档列表和自身页面读取均正确，双方用对方文档 ID 读取页面均返回文档不存在。该验证说明 SDK 客户端可在运行时按目录新建并使用；这不是 data-assistant 管理端或 HTTP 多租户服务已实现动态建库，也不涵盖进程池资源上限与并发。

**PageIndex 路径与权限边界实测（2026-12-03）**：另行创建一个直接指向 beta 目录的 `PageIndexClient`，使用 beta 文档 ID 可成功读取其页面；SDK 没有在该调用中判断数据助手用户角色。故此前不同客户端的交叉读取失败依赖服务端选择不同目录，本身不构成用户鉴权；实际接入必须由可信服务先检查用户权限并决定可使用的知识库和目录，不将目录选择权交给模型或未授权调用方。

**PageIndex 测试数据清理（2026-12-03）**：已使用 SDK 删除本轮剩余测试文档并确认相应列表为空，三份合成测试 PDF 与临时文档 ID 文件已删除；临时测试脚本、依赖和目录仍保留于 `E:\CloudProjects\agent\.tmp\kb-isolation-20261202`，未使用或上传用户真实资料。

**PageIndex 共享目录跨进程初步实测（2026-12-03）**：在本机 Windows 临时目录使用 PageIndex 0.8.3 SDK 对两份合成 PDF 建立不同目录索引（调用框架无模型摘要/优化的结构抽取）；通过 Docker Desktop bind mount 将该目录提供给一个 Linux 测试容器。容器用官方 `local_store.py` 读回两库页面并验证交叉编号不可读，再写入第三个库的测试文档；容器退出后新建另一个容器，读回三个目录的数据；宿主机新建 SDK 客户端也可读回容器写入的测试页面。本次通过的是单台 Windows 主机及 Docker Desktop 间的文件共享、顺序读取和写入；第三份文档由底层 `DocStore` 构造，并非容器中完整 PDF 导入。它不证明跨物理机、NFS/SMB、MinIO 对象存储、生产共享存储故障恢复或并发写入已经可用；测试不含真实用户资料。

**跨系统 SDK 补充读取（2026-12-03）**：使用新的 Linux 测试容器，在只读方式挂载临时 SDK 依赖、无网络的条件下，直接运行 PageIndex 0.8.3 `PageIndexClient`，通过共享目录按各自的文档 ID 读取 Windows 宿主机真实 SDK 生成的两个测试 PDF 索引及第 2 页内容，均通过。仍是同一物理主机，未验证跨机器共享、真实模型或并发写入。

**共享目录长期运行客户端更新读取（2026-12-03）**：在 Linux 容器内创建 PageIndex SDK 客户端并保持进程运行；客户端读取已有 beta 文档后，Windows 宿主机通过 SDK 底层 `DocStore` 完成写入另一条合成测试文档，再通知容器读取。容器内同一客户端无需重建即可读到新增页面，文档列表也包含新旧记录。首次尝试因测试客户端等待 30 秒超时后宿主机才写入而失败；延长测试等待时间并使用新的标记复测通过。该实验是宿主机完成写入后的顺序读取，不能推断并发写入或写入中断时的安全性；使用的仍是同机 Docker Desktop 共享目录。

**PageIndex 索引经 MinIO 手动保存与恢复实测（2026-12-03）**：将上述合成 PDF 的一个 PageIndex 索引目录打包成 ZIP，通过 MinIO 客户端写入本机专用测试桶，再下载到另一本机目录并解压；新 Python 进程创建 PageIndex 0.8.3 本地 SDK 客户端，可用原文档 ID 读回第 2 页标记及文档状态。该次验证通过，但它是**人工打包与对象上传/下载的实验**，未调用项目 `ObjectStorage` Java 接口，未证明 PageIndex 原生支持 S3/MinIO 路径，也未证明自动同步、跨物理机、并发写入、失败回滚、快照一致性或增量更新可用；不能直接据此确定生产方案。

实验使用的 MinIO 测试对象和专用空桶已删除；临时文件均为合成资料。

**单个 Python HTTP 进程管理双知识库实测（2026-12-03）**：使用本机临时、仅监听 `127.0.0.1` 的验证服务，在同一 Python 进程通过 HTTP 按知识库标识分别初始化两个 PageIndex 0.8.3 客户端及两个 LightRAG 1.5.8 对象；分别导入合成 PDF 和文本。PageIndex 使用不同本地目录、真实 PDF 结构抽取但关闭模型摘要与优化；LightRAG 图、状态和向量使用独立 PostgreSQL + pgvector 测试库，模型和 embedding 为固定测试替身。两库检索请求返回同一服务 PID，分别读回各自 PDF 页面和 LightRAG 文本，结果不包含对方标记。此验证服务为一次性验证替身，未实现用户角色授权、并发控制、真实模型、共享 PageIndex 存储或生产部署；不代表项目中已完成接入。

**单进程动态新增第三库实测（2026-12-03）**：在上述双库已导入并被查询后，不重启临时 HTTP 进程，通过 HTTP 注册第三个知识库并导入合成资料；同一进程中 PageIndex、LightRAG 各自按该库目录 / workspace 建立并读取索引，第三库结果只含自身标记，原有第一库依然返回自己的标记。该实验是单机顺序调用、验证用路由；不代表知识库管理端、授权、跨节点恢复或高并发已经实现。

**Python HTTP 验证服务进程重启（2026-12-03）**：停止上述验证服务，启动不同 PID 的新 Python 进程；由测试客户端**显式重新注册已知的三个知识库编码**，重新建立 PageIndex 客户端及 LightRAG 对象，继续使用同一台机器的本地 PageIndex 索引目录和独立 PostgreSQL 测试库。三库均能分别读回各自此前的 PDF 页面和 LightRAG 文本，结果不含其他库的标记。此实验验证显式重新装配后的索引读取，不证明服务已从持久化业务配置自动发现知识库、跨物理机恢复、重启中断任务恢复或权限隔离；PageIndex 目录仍是本机目录而非 MinIO 挂载。

**本轮测试资源清理（2026-12-03）**：临时 Python 服务进程已正常停止，独立 PostgreSQL 测试数据库已删除，使用过的 Docker 测试容器均已退出并移除，MinIO 专用测试对象及桶已删除。单独清理两个测试信号文件的 `Remove-Item` 命令被自动审批拦截，未提供具体原因；为避免重复尝试，合成测试文档、索引、信号、临时验证代码和日志保留在 `E:\CloudProjects\agent\.tmp\kb-page-sharing-20261203`，不属于项目代码。

**本机 PostgreSQL 扩展检查（2026-12-02）**：连接本机 PostgreSQL 18 查询 `pg_available_extensions`，未发现 `vector`。因此当前本机环境不能直接启用 pgvector；这不影响普通表图存储的源码能力判断。未改动现有业务数据库，正在准备单独的 pgvector 测试环境。

**LightRAG PostgreSQL 图存储实测（2026-12-02）**：使用官方 `lightrag-hku` 1.5.8 的 `PGTableGraphStorage`，在本机 PostgreSQL 18 的独立临时数据库中，由同一个 Python 进程初始化两个不同 workspace；写入同名节点但不同标记，以及各自独有的节点和关系。首次写入进程退出后，另起进程读取：两个同名节点各自返回正确内容，无法从本库读到对方独有节点或关系。再由第三个进程删除一个库的同名节点，另一个库的同名节点和关系仍在。上述直接存储 API 验证通过；未调用模型或完整索引检索流程，未覆盖向量、文档状态、缓存、应用角色权限、多实例并发及故障恢复，不能当作完整知识库隔离验收。

**LightRAG PostgreSQL 原文与文档状态实测（2026-12-02）**：在上述独立临时数据库中直接使用 1.5.8 `PGKVStorage` 的 `full_docs` 和 `PGDocStatusStorage`，一个 Python 进程初始化两个 workspace，写入同一文档 ID 对应的不同原文及状态；另起进程各自读取正确原文和状态，跨 workspace 不存在对方独有 ID；第三个进程删除其中一侧的同名原文和状态后，另一侧仍可读。测试通过。此项仅覆盖原文 KV 和文档状态的底层接口；不覆盖其他 KV 命名空间、向量、完整文档处理及用户授权。

**LightRAG 本地向量召回实测（2026-12-02）**：使用 1.5.8 `NanoVectorDBStorage` 和人为构造的固定四维向量，在两个 workspace 中写入相同 ID、不同标记；结束写入进程后由另一个进程分别查询，各自只召回自己的标记；第三个进程删除其中一侧向量后，该侧查询为空，另一侧仍可召回。此测试通过的是本地文件向量后端和测试替身 embedding，**不是 pgvector**，不代表 PostgreSQL 向量后端、真实语义质量、完整问答或多节点共享已验证。官方源码将该本地后端定位为小规模测试用途。

**LightRAG PostgreSQL workspace 覆盖风险复现（2026-12-02）**：在隔离临时库中分别构造两个不同 workspace 的 `PGTableGraphStorage`，但显式设置相同的 `POSTGRES_WORKSPACE`；初始化后检查到两个对象的实际 workspace 都变成该固定值。未写入业务数据。该结果证明此图存储配置可以破坏预期的多库隔离；不能以初始化参数不同就断言隔离，其他存储后端的实际生效配置也须逐一核查。

**SDK 初次导入失败观察（2026-12-02）**：LightRAG 1.5.8 小样本 SDK 测试首次因测试替身 tokenizer 缺少接口而分块失败；`ainsert` 调用没有向测试脚本抛出异常，单靠它返回无法证明文档处理成功。此为一次测试环境故障，不代表真实文档或模型必然失败；后续验证应检查文档最终状态及检索结果，不能只看调用是否返回。

**LightRAG SDK 导入与跨进程召回实测（2026-12-02）**：修正测试 tokenizer 后，在一个 Python 进程内创建两个不同 workspace 的官方 1.5.8 `LightRAG` 对象，使用同一临时 PostgreSQL 保存图、原文和文档状态，以各 workspace 的本地 `NanoVectorDBStorage` 保存向量；使用固定的模型与 embedding 测试替身，向两个 workspace 导入相同文档 ID、不同合成文本，确认两个文档状态均为 `processed`，日志显示分别抽取 2 个实体和 1 条关系。导入进程结束后，新 Python 进程重新初始化两个对象，调用 SDK 的 `aquery_data`（`naive` 模式）；各自召回自己文本且没有对方标记。验证通过；使用的是本地向量与替身模型，未覆盖真实模型语义、PGVectorStorage、PageIndex、HTTP 服务、用户授权或跨机器故障恢复，也未在查询结果中单独断言关系召回。

**LightRAG SDK 图谱混合召回补充实测（2026-12-02）**：对上一项已经导入的两库重新启动 Python 进程，调用 `aquery_data` 的 `hybrid` 模式，提供相同的实体和关系测试关键词；返回内容中两库分别出现自己的独有实体和关系描述，不包含对方独有实体。两侧日志各显示召回 2 个实体和 1 条关系。测试仍使用固定 embedding 和抽取模型替身、本地向量后端及 PG 图存储；不代表真实问答、pgvector 或角色权限已验证。

**pgvector 测试环境准备（2026-12-02）**：隔离的 `pgvector/pgvector:pg18` Docker 镜像拉取长时间未完成，本轮中止拉取；因此没有运行 PostgreSQL 向量隔离验证。不能将本地 `NanoVectorDBStorage` 的结果当作 pgvector 的验证结果。

**本机 pgvector 安装准备（2026-12-03）**：本机是 PostgreSQL 18.6、Windows x64，开发头文件可用；当前进程非管理员，向 PostgreSQL 安装目录写入测试被拒绝。pgvector 官方 Windows 构建方式需要 MSVC，未发现现成 MSVC 工具链；尝试本机 MinGW 编译源码时，链接因 `pg_strtof` 未解析而失败，未将该构建物用于安装。已准备 pgvector 官方 v0.8.7 源码、微软签名有效的 Build Tools 安装程序及安装脚本，脚本语法检查通过；启动管理员安装时 Windows 返回“操作已被用户取消”，安装未启动。尚未安装或启用扩展、验证 PostgreSQL 向量隔离；后续需要管理员授权才能继续。准备文件位于 `E:\CloudProjects\agent\.tmp\kb-isolation-20261202`，不属于项目源码。

**管理员启动再次尝试（2026-12-03）**：用户再次明确允许安装，并表示已点击授权；使用 Windows PowerShell 的 `RunAs` 再次启动时，Windows 仍返回“操作已被用户取消”，安装日志未创建，安装进程未确认启动。不能据此认定用户未授权；当前受限于系统提权未成功，pgvector 仍未安装，待用户从管理员 PowerShell 运行已准备的安装脚本后继续验证。

**pgvector 安装与基础验证（2026-12-03）**：用户再次同意并完成 Windows 管理员授权后，安装微软 C++ Build Tools，使用 pgvector 官方 v0.8.7 源码及 PostgreSQL 18.6 开发头文件编译并安装扩展文件。随后新建独立临时数据库 `da_kb_vector_20261203`，执行 `CREATE EXTENSION vector` 成功，查询得到扩展版本 `0.8.7`，两个正交测试向量的余弦距离为 1。该结果验证扩展可在本机独立数据库中加载并计算，不表示已在业务数据库启用，也不代表 LightRAG 多库向量隔离已经通过。

**LightRAG PostgreSQL 向量存储隔离实测（2026-12-03）**：在上述独立数据库中使用 LightRAG 1.5.8 的 `PGVectorStorage`，以固定四维测试 embedding 初始化两个不同 workspace，向两库写入相同 ID、不同内容，成功创建 pgvector HNSW 索引。写入进程结束后，另一个 Python 进程分别查询，两库各自只召回自己的内容；第三个进程删除一侧记录并刷新后，该侧查询为空，另一侧仍可召回。测试通过。此项直接覆盖 PostgreSQL 向量存储 API，embedding 为测试替身；不代表真实模型质量、应用角色权限、HTTP 接入、并发或跨机器故障已验收。

**LightRAG SDK + PostgreSQL 全存储隔离实测（2026-12-03）**：同一 Python 进程创建两个 `LightRAG` 1.5.8 对象，图、原文、文档状态及向量均使用临时 PostgreSQL；用合成文本、固定 embedding 和模型替身分别导入同一文档 ID 的不同内容，确认两边文档状态为 `processed`。导入进程退出后，另起 Python 进程，通过 SDK `aquery_data` 的 `naive` 和 `hybrid` 模式分别查询；各库的文本、实体和关系只含自己的测试标记。验证通过，未覆盖真实模型、对外 HTTP 服务、角色授权、PageIndex 或跨机故障恢复。

**业务库启用扩展（2026-12-03）**：基于用户允许在本机安装扩展，在数据助手本机数据库 `doctor_assistant` 执行 `CREATE EXTENSION IF NOT EXISTS vector`；查询确认该库已启用 `vector` 0.8.7。此动作只启用 PostgreSQL 扩展，尚未为知识库创建业务表或接入 LightRAG。

**测试数据清理（2026-12-03）**：隔离测试数据库 `da_kb_vector_20261203` 已删除并确认不存在；业务库保留刚启用的 pgvector 扩展。临时目录中的测试脚本、依赖、官方源码和安装日志仍保留，未包含真实知识资料或模型凭据。

**临时环境清理（2026-12-02）**：测试用 PostgreSQL 独立数据库、Docker 容器和专用网络已删除；现有业务数据库未修改。临时脚本、依赖和模拟数据目录 `E:\CloudProjects\agent\.tmp\kb-isolation-20261202` 的批量删除被自动审批拦截，目录保留待处理，其中不包含实际知识资料或模型凭据。

### LightRAG v1.5.8

- [官方 Python 示例](https://github.com/HKUDS/LightRAG/blob/v1.5.8/examples/lightrag_gemini_workspace_demo.py#L64-L126)在同一进程创建并初始化两个不同 `workspace` 的 `LightRAG` 对象，分别插入和查询。这是源码中的多对象示例，不是本项目实测，也未验证大量动态 workspace、PostgreSQL 模式、并发、故障恢复或权限隔离。
- [默认 API Server](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/api/lightrag_server.py#L2641-L2644)启动时使用配置的 `args.workspace` 创建 `LightRAG` 对象；[查询路由](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/api/routers/query_routes.py#L371)绑定该对象，查询请求模型和调用链中未发现按请求切换 workspace 的字段。不能把官方默认 REST 服务说成已验证支持一个服务按请求动态切换知识库。
- [PGTableGraphStorage 源码](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/kg/pgtable_impl.py#L80-L96)的节点及边主键包含 `workspace` 和 `namespace`，为图数据分区提供基础；图分区不证明 KV、向量、文档状态、缓存及来源的隔离和删除一致性已全部验证。
- [PGTableGraphStorage 初始化](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/kg/pgtable_impl.py#L531-L538)中 `POSTGRES_WORKSPACE` 或配置文件中的 workspace 可覆盖对象自身的 workspace；若所有对象都被固定覆盖，可能落到同一空间。实际接入必须核查图、向量、KV、文档状态各后端的有效 workspace，不能只看对象初始化参数。
- 基于上述 SDK 示例，可将**自建一套受控 Python 适配服务，按可信知识库标识选取不同 workspace 对象**作为待验证候选，而非现成能力或已定方案。初始化、对象回收与资源消耗、存储配置覆盖、动态创建、相同 workspace 多进程访问、并发、恢复和版本升级均需实测。角色授权应由数据助手执行，workspace 不能代替授权。

### PageIndex v0.8.3 本地 SDK

- [客户端源码](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/client.py#L576-L593)及[本地 API](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/local_api.py#L191-L210)支持设置 `storage_path`；[本地存储源码](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/local_store.py#L73-L125)按该目录保存文档树、页面和清单。从接口形态看，一套自建 Python 进程可尝试为不同知识库选用不同客户端和存储路径；这是集成候选，尚非运行验证。
- 本地 SDK 的文件夹、集合及元数据筛选与 Cloud 能力不同，[相关接口](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/client.py#L2410-L2435)标明部分筛选仅适用 Cloud。目录或文档 ID 不是用户权限；服务必须先授权，再选择允许读取的范围。
- 本地存储默认是本地文件，不自动进入项目对象存储。源码的文件锁依赖 `fcntl`，Windows 上退化为无锁；不同操作的锁覆盖及共享文件系统多节点语义尚未验证。跨节点共享、备份恢复、并发读写和故障恢复不能据此宣称可靠。

结论：现有源码提供了在**一套自行集成的服务内**使用多个 LightRAG 对象和 PageIndex 客户端的可行线索，但不证明原生 REST 开箱即用，也不证明隔离、动态扩容和生产可靠性已经满足需求。下一步需针对两个知识库分别写入和召回，在真实 PostgreSQL 及拟选的 PageIndex 共享存储上验证隔离、重启恢复和权限撤销；涉及核心设计或较大改动时先按约定与用户确认。

**独立 PageIndex 验证服务及并发读取（2026-12-03）**：使用仅监听本机回环地址的临时 Python HTTP 包装进程，在不同目录用 PageIndex 0.8.3 SDK 为两个知识库导入两份合成 PDF。两个不同客户端进程通过同步屏障同时请求同一服务，分别验证跨库并发读取和同库并发读取；读取的第二页标记和页码结构正确，两个请求的服务 PID 相同；跨库使用对方文档 ID 返回不存在。索引时使用 SDK 自带 PDF 结构提取，但关闭模型摘要与优化，未调用真实模型。包装服务仅供实验，不是 PageIndex 原生数据库服务或项目生产实现；只验证本机并发读取，不证明写并发、用户权限或多机部署。

**独立 PageIndex 验证服务重启（2026-12-03）**：停止上述服务后，客户端连接失败；使用相同本机索引目录启动不同 PID 的新服务后，两个知识库按原文档 ID 均读回第二页标记及页码结构，alpha 仍不能读取 beta 的文档 ID。此实验是同机重启并沿用原目录，不能证明跨机器迁移、磁盘故障、自动高可用或请求中断恢复。合成文档已通过 SDK 删除并确认不可读，测试服务已停止；临时 PDF、索引目录、验证脚本和日志保留在项目外 `.tmp/kb-pageindex-db-service-poc`。

**真实资料结构抽查（2026-12-03）**：在本机只读抽查 `（a）Agent（A2A）.xmind` 和 `（a）人工智能-大模型.xmind` 的 `content.json`。两份均各有一个画布，分别遍历到 29 和 36 个节点，这些节点均有 ID 和标题，层级最深分别为 12 和 11，可沿父子链构造节点路径；分别有 1 和 9 个节点含备注，前者另有 8 个节点含链接、8 个节点含图片信息，ZIP 中有 9 个 resources 条目。该统计只表明字段存在，不证明备注、图片、附件、链接的内容或全部格式已被正确解析，也不代表所有 XMind 文件一致。

**真实 PDF 文本抽查（2026-12-03）**：用本地 pypdfium2 只读 `小林coding-图解redis数据结构-亮白风格-v1.0.pdf`，共 37 个物理页和 38 条目录项；第 1、10、30 物理页各可提取非空文本，分别为 488、709、746 字符。该结果不保证全文件、扫描 PDF 或页码与印刷页码均准确；未调用外部模型，未验证语义检索或来源链接。

**真实 PDF 的 PageIndex 结构与页面读取（2026-12-03）**：使用 PageIndex 0.8.3 本地 SDK 导入上述 37 页 Redis PDF，调用框架自身的 `page_index_flash(summary=False, optimize=False)`，不调用外部模型；文档状态为 completed，结构返回两个根节点，其页范围分别为 1–1 和 1–37，可按物理页码读取第 1、10、30 页文本。执行时 PDF 解析器输出 `Invalid parent xref., rebuild xref` 警告但本次读取完成；部分中文字符以兼容字形呈现，尚未核对全文或解决文本规范化问题。这里验证的是导入、树和指定页读取，不证明目录章节正确、模型检索召回、语义质量、PDF 原文 URL 或真实用户授权。SDK 测试文档已删除，测试索引目录位于项目外 `.tmp/kb-pageindex-real-pdf-validation`。

**LightRAG 相同内容来源行为实测（2026-12-03）**：使用 1.5.8 SDK 在同一 workspace 向一次 `ainsert` 传入两条内容相同、文档 ID 和来源名不同的合成资料。`document_a` 状态为 processed，直接按传入的 `document_b` 查无状态；另有一条生成的重复记录，状态 failed、标记 `content_hash` 重复并记录 original_doc_id 指向 `document_a` 和 source_b；naive 检索只返回 source_a。该现象说明不能仅凭 `ainsert` 返回成功就认定两个来源都已索引，也不能假设检索自动列出所有重复原文件。用户已明确首期文件级来源即可；同内容多来源的展示、关联与删除行为仍须按实际业务处理，不得虚构或静默标记成功。本实验使用合成文本、测试替身大模型和本地文件存储，不代表 PostgreSQL 并发或删除行为已验证。

**项目真实模型单机链路（2026-12-03）**：用合成 XMind、隔离 PostgreSQL 索引库、项目的本地对象存储和真实生效的对话模型配置，自动解析并完成 LightRAG 索引；通过真实网关按 `knowledge.search` 编码解析并检索，两次耗时约 3.2 和 3.55 秒，返回中文原文及与上传文件匹配的来源路径。直接访问知识库服务另一次约 3.7 秒，同样读到正确中文和文件标识。普通用户对原文未授权返回 403、授权后元信息及字节一致的文件返回 200、撤权后再次返回 403。临时业务记录、对象和隔离索引数据库已删除，原有接口角色授权已恢复。仅证明上述单机小样本链路，不证明跨节点、MinIO、真实资料召回质量或复杂问题耗时；完整 Agent 对话、对话界面可点击来源尚未验收。

**PageIndex 本地版与真实模型的分项检查（2026-12-03）**：0.8.3 本地 `submit_query` / `get_retrieval` 为云端接口；本地版提供 `chat(citations=True)`、`get_citations`、结构和页内容读取。`get_citations` 对引用标记解析及文档名称匹配不等于证明引用支持回答，引用页仍须实际读取和核对。项目外临时环境用一页合成 PDF、系统当前对话模型和 SDK 本地索引配置（`optimize=off`）成功构建结构，约 16 秒；后续聊天首次因临时环境缺少 `openai-agents` 依赖失败，不能认定模型或 SDK 本身不兼容，正在补齐依赖。上述验证没有接入业务服务或共享生产索引。

**LightRAG 文档重试及删除源码检查（2026-12-03）**：1.5.8 `apipeline_process_enqueue_documents` 文档说明会处理所在 workspace 中待处理、失败及异常中断的文档，并非指定单个文档的重试接口；直接当成“只重试此文件”可能额外处理其他文档。`adelete_by_doc_id` 声明清除文档与片段并对受影响图谱重建，可能调用模型且可失败或需要恢复；重复文件和原文件的依赖关系仍需结合项目验证。因此暂不能只切换业务状态或简单删除数据库行，就认定重试、删除和索引一致性已完成。

**删除与重复来源的隔离实验（2026-12-04）**：使用独立 PostgreSQL + pgvector、合成文本、本地 embedding 和大模型测试替身，插入相同内容的两个不同文档 ID，确认第二次被标记为指向第一条文档的重复记录。对第一条调用 SDK `adelete_by_doc_id` 返回 success，原文档状态消失；重复记录仍保留指向已删除原文档的 `original_doc_id`。临时数据库已删除。该实验仅检查重复引用和原文档状态，未断言所有图谱关系、向量、原文文件或多实例并发结果；不能把 SDK 返回 success 等同于项目的重复来源已自动修复。

**PageIndex 本地问答与引用补充实验（2026-12-04）**：补齐 SDK 的临时依赖并配置 Windows 的 pywin32 模块路径后，使用上一项已索引的合成一页 PDF、系统当前对话模型和 `chat(citations=True)` 实际提问；本次约 15 秒返回答案，`get_citations` 返回一条对应文档的引用，按引用读取页面得到包含 `remove` 的原文。本次证实单个合成问题的本地 SDK 调用可行；未核验长文档、中文、证据是否支持全部回答、项目 HTTP 接入、跨知识库授权、性能及多节点共享。之前两次本地问答失败分别为临时环境缺依赖和 Windows 模块路径问题，不能当成模型不兼容。
