# 知识库组件模型接入调研

调研日期：2026-12-03。范围：本机已安装的 PageIndex 0.8.3 和 LightRAG 1.5.8 源码、各组件及模型提供方官方资料。未读取密钥，未调用任何真实模型接口、未外发用户资料；以下是接口和候选调查，不是对当前项目链路或模型效果的验收。

## 两个组件如何接入已有对话模型

- PageIndex 0.8.3 [客户端源码](https://github.com/VectifyAI/PageIndex/blob/v0.8.3/pageindex/client.py)：本地索引支持指定 `index_model` 和 `index_backend`，后者可提供 LiteLLM 参数 `api_key`、`api_base`；问答侧有单独的 `chat_model` 和 `chat_backend`。**客户端顶层 `api_key` 指 PageIndex Cloud 密钥，不是本地模型提供商的密钥**；本项目如果用本地索引，不能误传到该字段。模型名的 provider 前缀、基础地址、参数兼容性、凭据更新后的对象刷新和实际连接须验证；不要使用改写进程全局环境变量的方式作为已验证的并发配置隔离方案。
- LightRAG 1.5.8 [OpenAI 适配源码](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/llm/openai.py)的 `openai_complete_if_cache` 显式支持 `model`、`base_url`、`api_key`；`openai_embed` 有独立的模型、地址、密钥参数。[SDK 示例](https://github.com/HKUDS/LightRAG/blob/v1.5.8/examples/lightrag_openai_compatible_demo.py)展示 OpenAI 兼容集成。支持参数不等于现有模型服务已测通，须验证其 API、结构化结果、限流和失败行为。
- 因 PageIndex 和 LightRAG 是独立 Python 服务、现有配置和密钥由 Java 管理，如何从数据库获得解密后的密钥和如何进行内部安全传递、何时刷新，是项目接入设计问题；不能假设 Python 能直接复用 Java 加解密类，也不能把密钥给模型或普通用户。
- 先前验证关闭 PageIndex 模型摘要/优化并使用 LightRAG 模型替身，只证明存取及隔离；真实模型的索引质量、调用成功率和中文问答效果均未测。

## Embedding 候选

**已排除的云端参考：阿里百炼 `text-embedding-v4`，1024 维**。用户明确要求 embedding 本机运行，不作为本项目接入候选。官方 [OpenAI 兼容接口文档](https://www.alibabacloud.com/help/en/model-studio/embedding-interfaces-compatible-with-openai)列明该模型支持中文和多种编程语言，默认 1024 维，单次最多 10 条文本、单条最多 8192 tokens（以实际地区及服务文档为准）。以下信息仅供历史参考，**不是已测的本项目效果排名**。LightRAG 批大小应与供应商限额匹配；该 API 不支持 sparse 输出，不能把它当关键词检索能力。使用它需要相应账号、模型权限与密钥，不可假定现有聊天模型 key 可用；真实资料会发送至供应商。

**本地部署候选：`Qwen3-Embedding-0.6B`，默认 1024 维**。官方 [模型卡](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B)列明 32K 上下文、1024 维、多语言及任务指令支持。可避免将文本发给外部模型提供商，但需要额外部署模型及推理服务；硬件资源、吞吐、与 LightRAG 的 API 兼容性尚未实测。官方示例区分查询指令和文档输入，实际接入应核查输入约定，不能简单假定所有兼容接口自动处理。

**用户决定（2026-12-03）**：Embedding 模型须在本机运行，不使用云端 embedding API。`Qwen3-Embedding-0.6B` 是待验证的本地候选，尚未选定；应结合实际机器资源、模型接口及少量真实问题验证效果和运行成本。对话大模型仍沿用系统已有配置，是否外发资料取决于当前配置，两者分别处理。

## 索引维度与变更

- 向量维度需与模型实际输出一致；本机 LightRAG 1.5.8 PostgreSQL 实现中的常规 HNSW / IVFFLAT 限制是 2000 维，1024 维满足此维度条件，但吞吐和效果仍需测试。维度不能自行随意更改而不核对实际模型输出。见 [PostgreSQL 后端源码](https://github.com/HKUDS/LightRAG/blob/v1.5.8/lightrag/kg/postgres_impl.py)。
- LightRAG [服务文档](https://github.com/HKUDS/LightRAG/blob/v1.5.8/docs/LightRAG-API-Server.md)提示更换 embedding 模型或输出维度需要处理现有向量并重新索引；应记录模型、维度和查询/文档输入约定，切换时先核查具体版本迁移行为，不将不同模型的向量混用。
- PageIndex 的树结构方案不要求为了 PageIndex 额外建 embedding 向量；如以后引入关键词或其他语义索引，需单独评估，不能把 embedding 当作精确关键词匹配的替代。

## 数据助手现有模型配置核查

- 项目 `deploy/migrations/V10__llm_provider.sql` 定义 `sys_llm_provider`：供应商、adapter、base_url、model、AES-GCM 加密后的 `api_key_cipher` 和启用状态；部分唯一索引限制同时至多一个启用配置。管理端通过现有配置管理，密钥解密根密钥由环境注入，数据库本身不保存明文 Key。
- `common/persistence/.../JdbcLlmProviderStore.java` 的 `findEnabled()` 解密当前启用模型；管理端列表和普通查询不返回明文。`agent-service/.../ConfiguredModelProvider.java` 在构造 AgentScope 模型时读取它，使用现有 provider、地址、模型名和 Key；模型不可用时不自动回退。当前 Java 枚举支持 deepseek、glm、kimi、minimax、openai，具体当前数据库启用哪项本次未查询，不能仅凭源码或历史测试判断。
- 本次代码搜索尚未发现专门的 embedding 配置及运行接入；现有表只有单一生效对话模型和单个模型名，不能假设相同模型、端点或 Key 也支持 embedding。首期需明确 embedding 的模型名、端点、凭据及输出维度，并复用现有密钥保护机制；具体配置承载方式和内部服务取用方式应基于现有代码进一步设计。
- 接入候选：知识库 Java 侧使用已有 `JdbcLlmProviderStore` 和解密能力读取当前生效对话配置，按受控内部服务边界供 Python 使用；也可评估内部模型调用代理。两条仅为待比较的接法，并非已验证实现。无论哪种，不能经模型上下文、前端、URL 或日志传递密钥；需验证凭据变更、服务认证、传输保护和实际供应商兼容性。是否支持配置热更新以实际实现为准。

**本机已有模型补充实测（2026-12-03）**：本机 Ollama 已有 `nomic-embed-text:latest`；临时启动本地 Ollama 后，用三条合成中文技术文本调用 `/api/embed`，结果为 768 维，目标文本相似度 0.8235、无关文本 0.4932。单次小样本仅证明本地接口能运行及该样本排序，不能证明中文技术资料效果、性能或优于其他模型；未接入 LightRAG、未下载模型，测试后停止本次启动的 Ollama 进程。

**进程内 embedding 实测（2026-12-03）**：在项目外 `E:\CloudProjects\agent\.tmp\embedding-inprocess-validation` 隔离安装 FastEmbed 0.9.1 / ONNX Runtime 1.32.0，下载 `BAAI/bge-small-zh-v1.5` 验证模型；使用本机 Python 3.12、CPU（2 线程）在同一 Python 进程内直接加载模型并计算向量，没有启动或调用 Ollama。依赖目录约 161.7 MiB，模型缓存约 90.8 MiB；首次加载含下载约 340 秒，离线使用本地缓存的另一次加载约 0.235 秒。测得进程工作集：Python 起始约 22.0 MiB，导入推理依赖后约 77.3 MiB，模型加载后约 180.4 MiB；再导入 LightRAG 并推理后约 247.3 MiB。这些数字是本机一次测量，非增量内存承诺或并发基准。

使用两条合成中文文档及一个问题，模型输出 512 维向量，相关文档与问题余弦相似度 0.8174、无关文档为 0.4669；进一步将进程内推理函数包装为 LightRAG 1.5.8 的 `EmbeddingFunc`，以 document / query 上下文调用，返回形状分别为 `(2, 512)` 与 `(1, 512)`，排序相同。此实验直接验证模型进程内运行和框架函数包装契约；未接入项目服务、数据库向量索引、真实文档或完整 LightRAG 导入检索，也未比较其他模型、并发、长文本、资源峰值及多进程内存。模型候选的 FastEmbed 描述为最大 512 输入 token，实际切分与超长处理须接入时核查；结果不足以确定最终模型。参考 [FastEmbed 官方支持模型列表](https://qdrant.github.io/fastembed/examples/Supported_Models/)。

**本地 embedding + LightRAG + PostgreSQL 小样本验证（2026-12-03）**：在新建的隔离临时 PostgreSQL 数据库启用 pgvector；使用 LightRAG 1.5.8 SDK、FastEmbed 进程内 `BAAI/bge-small-zh-v1.5`（512 维），分别向两个 workspace 导入合成中文技术资料，图、向量、原文和文档状态均使用 PostgreSQL。两份资料状态均为 processed；通过 `aquery_data` 的 naive 模式查询时，各 workspace 仅返回各自的合成文本，并带有导入时设置的 `file_path` 来源标识和 `chunk_id`。实体关系抽取大模型使用固定测试替身，不代表真实模型关系质量；未验证 XMind 节点路径映射、跨文件关系证据、原文 URL 或完整项目调用链。测试数据库已删除，合成结果与临时依赖保存在项目外 `.tmp/embedding-inprocess-validation`。
