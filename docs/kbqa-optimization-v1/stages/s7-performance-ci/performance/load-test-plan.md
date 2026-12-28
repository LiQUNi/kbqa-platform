# S7 性能负载协议（D-08 冻结）与压测计划

对应 [S7 spec](../spec.md) S7-AC-03/04、[validation](../../../validation.md)。本文件在首次正式负载测量**之前**冻结 D-08：硬件资源、模型条件、数据规模、并发档位、预热/时长/轮次、分位算法、阈值与预算。冻结后不得因结果不理想而事后调低阈值；如确需修订，按 decisions 流程追加变更登记并保留旧值。

状态与实测见 [ledger CP-068](../../../ledger.md#cp-068)。脚本、原始样本与性能报告在 S7-B 产出，届时只按本协议记录结果，不把未执行的数字写成实测。

## 1. 环境与资源归属（冻结）

| 项 | 冻结值 |
|---|---|
| 机器 | 本地开发机：AMD Ryzen 7 8845HS（8 核 / 16 逻辑线程），物理内存约 15.28 GB，Windows 11 家庭版中文版，D 盘可用约 410 GB |
| 运行时 | JDK 21.0.11（Oracle/OpenJDK 21 LTS），Maven 3.9.16，Spring Boot 3.4.4 |
| 应用拓扑 | 单实例 Spring Boot 单体；每轮独立进程、独立端口（`18xxx`，不占用在用端口）；H2 内存库 `jdbc:h2:mem:s7perf_<runId>`；`agent.storage.vector-store=memory`、`agent.storage.memory=memory`；不启动/不连接现有 compose、MySQL、Qdrant、Redis 或在用库/卷 |
| 模型条件 A（stub，主证据） | 应用通过 `spring.ai.openai.base-url=http://127.0.0.1:<stubPort>` 指向 S7-B 提供的本地 OpenAI 兼容 stub（仅 loopback，无外部调用、无费用） |
| 模型条件 B（LIVE，单独报告） | 仅使用已批准 DeepSeek 端点（`https://api.deepseek.com`），路由沿用 `kb_qa` 主 `deepseek-v4-pro`、备 `deepseek-v4-flash`；不调用其他供应商 |
| 检索/生成配置 | `agent.kb.chunking=legacy`、`agent.kb.retrieval.mode=hybrid`、`rerank=off`、`topK=5`；`agent.gateway.cache.enabled=false`（D-07 关闭路径）；`prompt-store-enabled=false`（内置 `kb_qa_plain`/`kb_qa_with_history`）；`temperature=0`；stub 模式下生成参数固定为 `max-tokens=256` |
| 语料 | 冻结的 S1 模拟语料：`docs/kbqa-optimization-v1/data/corpus-manifest.json` 所列 16 个模拟文档（含 v1/v2 发布手册与 OTA 退改/行李/会员等，全部为模拟/脱敏数据，无真实企业或个人数据）；入库后实际 chunk 数、文档 hash、manifest hash 写入每轮 manifest，跨轮不一致即作废该轮 |
| 数据归属与清理 | 全部为合成/模拟语料；仅存在于进程内 H2 与内存向量库；每轮结束停止进程即销毁；不写用户仓库外目录；如产生临时文件仅限 `target/` 与 `docs/kbqa-optimization-v1/evidence/`，清理只针对本轮已核验资源 |
| 负载工具 | k6 v0.54.0（Windows amd64 官方 release zip，下载到 `target/tools/k6/`，不提交二进制；sha256 写入 manifest）。选 k6 而非 JMeter：单二进制、脚本即代码、可输出 JSON 原始样本。若 S7-B 无法取得该二进制，追加阻塞检查点，不临时换成未冻结工具 |
| 压测期日志与样本格式（S7-B 正式测量前补充） | 压测期间 `logging.level.com.kbqa.observability.http/qa=WARN`，避免同步控制台日志 I/O 扭曲系统开销（trace 能力由 S7-A 单独证明）；k6 `--out json` 全量文件仅临时写入 `target/s7b-tmp/`，解析为逐请求紧凑样本 `raw/*.jsonl`（timeMs/durationMs/status，含全部失败请求；入库为 `.jsonl.gz` 以控制体积）后保存为证据；分位用该逐请求样本重算 |

## 2. 工作负载与场景（冻结）

| 场景 | 目标 | 请求 | 并发档位（VU） | 预热 | 稳态时长 | 轮次 |
|---|---|---|---|---|---|---|
| R（检索 only） | 检索/上下文开销 | 检索接口（不触发模型调用；使用固定 10 题、`topK=5`） | 1 / 5 / 10 | 2 s | 20 s | 3 轮/档位 |
| S（问答 stub，端到端） | 系统开销（含安全过滤、DB、检索、Prompt、网关、引用/信任校验、stub LLM） | `POST /api/kb/spaces/{spaceId}/ask`，固定 10 题循环，`conversationId` 每 VU 独立、每轮新建空间避免历史串扰 | 1 / 5 / 10 | 2 s | 20 s | 3 轮/档位 |
| L（LIVE 小样本） | 单列真实外部模型延迟/成本/成功率，不作系统能力外推 | 同 S 接口，5 道固定可答题（S7-B 执行前明确生成参数：production 路由主 `deepseek-v4-pro` 备 `deepseek-v4-flash`、`temperature=0`、`max-tokens=512`、内置 Prompt） | 1 | 1 个请求（丢弃延迟，但费用计入预算） | 5 个请求/轮 | 1 轮（不重复调参） |

- 固定 10 题（dev.jsonl 中可答、全部合成/模拟政策）：`bag-001, bag-002, bag-003, bag-004, bag-005, bag-006, bag-007, bag-008, bag-009, bag-010`（S7-B 可改为固定 10 题集合，但须在运行前写入 manifest，已冻结后不得按结果更换）。
- 固定 5 题（LIVE）：上述列表前 5 题。
- 冷/热定义：**cold** = 进程启动后第一轮（含 JIT/连接池/缓存预热前的首个稳态窗口前半段不剔除，单独报告首 10 个请求）；**warm** = 第 2、3 轮（其前 2 s 预热样本丢弃）。语义缓存已关闭，**不存在 cache-hit 热路径**，不得把 warm 解读为缓存命中收益。
- 每轮请求总数由 k6 实际完成数记录；失败/超时/非 2xx 保留在分母与原始样本中，不静默丢弃。
- 扩容实验（如做）必须作为独立配置另报，不改本协议总资源对比。

## 3. 指标口径与分位算法（冻结）

- 请求成功率 = HTTP 2xx 响应数 / 总发起请求数；错误率 = 1 − 成功率。问答场景另记录 `status` 分布（ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR），但性能错误率以 HTTP 2xx 为口径，不把业务安全退出计为系统错误（分别报告）。
- QPS 同时报告：发起吞吐 = 总请求数 / 稳态秒数；成功吞吐 = 成功请求数 / 稳态秒数。
- 延迟样本：k6 客户端观测的请求总耗时（ms），按稳态窗口内原始样本计算。
- 分位算法：nearest-rank：升序样本第 `ceil(p × n)` 项（n = 稳态窗口样本数，含失败）；样本不足 20 个的分位只作参考并注明 n。报告中位数/波动：3 轮各自 P50/P95/P99 与合并样本值。
- 阶段耗时/资源：来自 `/actuator/prometheus` 抓取（`kbqa_request_duration_seconds_*`、`llm_call_duration_seconds_*`、`http_server_requests_seconds_*`、`jvm_memory_used_bytes`、`process_cpu_usage` 等），每轮结束抓取一次快照；`stagesMs` 原始日志由章节 §2 应用产生但压测报告以 Prometheus 快照与客户端样本为主。
- 成本：按 D-07 单价（`deepseek-v4-pro` 9/27、`deepseek-v4-flash` 2/8 元/百万 token，2026-12-28 官方高峰/miss 保守口径）与 `llm_cost_micros_total` / 用量记录汇总；stub 轮费用记 0 并注明为本地 stub。

## 4. 冻结阈值（测量前）

#### 4.1 stub 轮（主性能门）

| 场景/档位 | 错误率上限 | P95 上限 | P99 上限 | 其他 |
|---|---:|---:|---:|---|
| R 检索 only c=1 | 1.0% | 300 ms | 600 ms | 进程存活，无 OOM |
| R 检索 only c=5 | 1.0% | 600 ms | 1200 ms | 同上 |
| R 检索 only c=10 | 1.0% | 1200 ms | 2400 ms | 同上 |
| S 问答 stub c=1 | 1.0% | 1000 ms | 2000 ms | `kbqa_request_total` 有记录 |
| S 问答 stub c=5 | 1.0% | 2000 ms | 4000 ms | 同上 |
| S 问答 stub c=10 | 1.0% | 4000 ms | 8000 ms | 同上 |

- 资源只报告不设硬阈值（CPU/堆/线程数写入报告）；出现 OOM 或进程退出视为该轮失败。
- 若任一档位超阈值：如实记录失败并按 S7-B 规则分析瓶颈；不得事后放宽阈值，修复后重跑全档位。

#### 4.2 LIVE 轮（单独报告，预算门）

| 项 | 冻结值 |
|---|---|
| 请求数 | 5 题 × 1 轮 + 1 次预热丢弃 = 6 次模型调用（主备降级链开启，若触发备用另计） |
| 并发 | 1 VU 串行 |
| 预算上限 | ≤ 1.00 元（1 000 000 微元），来自用户批准的 S6 新增 5 元预算余额（~4.34 元），不混用旧账；安全停止线 0.80 元，触线立即停止后续请求并如实记录 |
| 错误率上限 | ≤ 20%（n=5，至少 4 个 HTTP 2xx；低于则记录失败，不重试挑选） |
| 单请求成本上限 | ≤ 0.20 元（沿用 D-07；超限记录不发起/明确错误） |
| 延迟/SLO | 无硬 SLO（外部依赖波动，n 小），只报告 P50/P95（注明 n）、Token、费用、`status` 分布 |

## 5. 环境 manifest（每轮必写）

S7-B 脚本在每轮前后写入 `evidence/s7-b/manifests/<runId>.json`，至少包含：`gitSha`、`gitDiffHash`（未提交差异）、`corpusManifestSha256`、`corpusDocs`、`chunkCount`、`spaceIds`、`questionIds`、`retrievalMode/rerank/chunking/topK`、`promptKey/version`、`modelMode`（stub/live）、`models`、`concurrency`、`warmupMs`、`steadyMs`、`rounds`、`stubScriptSha256`、`k6Version`、`appPort`、`dbName`、`jvmArgs`、`startedAt/endedAt`、`thresholds`、`budget`、`resultSummary`。第二轮复跑必须复用同一 manifest 字段与输入文件；字段/语料/配置变化时需记录新 runId 并说明原因。

## 6. 停机、恢复与证据

- 超出 LIVE 预算/归属不明/进程异常增长/端口被占用：立即停止负载与进程，保留已产生样本，写 ledger 阻塞/失败记录，不删原始失败样本。
- 每轮结束：
  1. 抓取 `/actuator/prometheus` 与 `jvm`/`process` 关键指标快照；
  2. 保存 k6 原始 JSON（每请求样本）与汇总；按 nearest-rank 重算 P50/P95/P99 并保存重算脚本输出；
  3. 保存 stub/live 证据、应用日志片段（脱敏）与 manifest；
  4. 汇总为 `evidence/s7-b/report.md`；S7-C 再汇总核心验收索引。
- 不在正式协议外挑轮次/挑样本；失败轮次仍纳入报告。

## 7. S7-B 执行期变更登记（阈值未改）

- **首轮失败（保留）**：ask 场景 c=10 第 1/2 轮出现 P99≈30.1s 超 8000ms 阈值（P95≈300ms、错误率 0），结果与原始样本保留在 `evidence/s7-b/failure-attempt-1/`。
- **根因**：问答外层 `@Transactional` 持有 1 条 Hikari 连接；`UsageRecorder.record` 为 `REQUIRES_NEW` 需第 2 条连接。默认 `maximum-pool-size=10` 在并发 10 时需要 20 条连接，池耗尽后等待 `connectionTimeout=30000ms` 超时，异常被 UsageRecorder 吞掉故仍 HTTP 200，但尾延迟 30s。
- **修复**：仅调整连接池上限 `spring.datasource.hikari.maximum-pool-size=${DB_MAX_POOL_SIZE:24}`（满足 2×并发上限 10 + 余量），不改事务传播/S6 计费不变量、不改负载、不改阈值；测试上下文同值并写入 manifest `hikariMaximumPoolSize`。
- **残余**：若并发继续增大超过池/2 仍可能复现嵌套连接等待；后续如需更高并发，需评估把用量落库移出外层事务或在生产库按 2×并发配置连接池。修复后按原协议重跑全部档位并覆盖 `results-ask.json`，失败首轮仍保留。

## 8. S7-D 补充条件登记：Qdrant 向量后端（不改主结论）

本节是在 D-08 冻结后**新增的补充条件**，用于 S7-AC-04 中“Qdrant”一项的实测；第 1–5 节的冻结协议、阈值与主结论均不变。

- **唯一变量**：`agent.storage.vector-store=qdrant`（隔离 Qdrant 容器，`127.0.0.1` 高位端口、无宿主卷、初始为空），dense 侧改为 gRPC 检索；其余（16 篇合成语料、`bag-001..010`、chunking=legacy、retrieval=hybrid、rerank=off、topK=5、cache 关闭、temperature=0）与 S7-B 相同。
- **embedding 条件**：本地确定性哈希 stub（128 维，零费用）。**不是**真实 embedding 服务，因此该条件不证明真实语义召回质量，只证明“Qdrant 后端链路可用且在冻结阈值内”。
- **负载与分位**：沿用第 2–4 节检索档（并发 1/5/10、预热 2s、稳态 20s、3 轮、nearest-rank），阈值 P95/P99 = 300/600、600/1200、1200/2400 ms、错误率 ≤1%，**未放宽**。
- **新增不变量断言**：`Qdrant points_count == DB active(enabled) chunk 行数`；不相等即视为“检索未全部落库/回退”，测试失败。
- **规模声明**：32 点低于 Qdrant `indexing_threshold=10000`，`indexed_vectors_count=0`，实际为**全量扫描**，不得外推为生产规模 HNSW 表现。
- **执行与证据**：`S7DQdrantRetrievalTest`（`-Ds7d.qdrant=true`）；结果与原始样本见 `evidence/s7-d/qdrant-condition/**`，判定与限定见 `evidence/s7-d/report.md`。
