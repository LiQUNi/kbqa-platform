# S7-B 报告：按 D-08 冻结协议的固定负载、瓶颈修复与 LIVE 小样本

对应 [S7 plan](../stages/s7-performance-ci/plan.md) S7-B、[S7 spec](../stages/s7-performance-ci/spec.md) S7-AC-03/04 与 [load-test-plan.md](../stages/s7-performance-ci/performance/load-test-plan.md)（D-08）。状态以 [ledger CP-069](../ledger.md#cp-069) 为准。

## 1. 触发、工作卡与范围

- 触发：CP-068（S7-A，`c91164d`）后进入 S7-B；按 D-08 执行 stub 全档位（检索 only / 问答 stub）与 LIVE 小样本（5 题 1 轮）。
- 允许文件：`scripts/performance/{k6-load.js,questions-s7.json}`、`S7BLoadTest`、`S7BLiveSampleTest`、`evidence/s7-b/**`、D-08 执行期变更登记（`load-test-plan.md` §7）、`application.yml` 连接池修复、台账与 README 锚点。
- 白名单外必要修复（S7-B 失败后按计划定位并修复）：`application.yml` 与 S7-B 测试上下文将 `spring.datasource.hikari.maximum-pool-size` 设为 24（原因与证据见 §4）；不改事务传播、不改 S6 计费不变量、不改负载与阈值。
- 排除：未改 S4/S5/S6 业务判定；未启用缓存；未接 Grafana/Prometheus 运行实例（S7-C）；未 push/merge/tag/deploy。

## 2. 环境、数据与 manifest

- 机器：AMD Ryzen 7 8845HS（8C/16T）、约 15.28 GB 内存、Win11 中文、JDK 21、Spring Boot 3.4.4；单实例测试上下文，随机端口，H2 内存库，内存向量库；每轮独立进程；不触碰现有 compose/MySQL/Qdrant/Redis。
- 数据：`docs/kbqa-optimization-v1/data/corpus-manifest.json` 的 16 篇模拟/合成文档入库为同一私有空间：14 个文档（2 组同名 v1/v2 合并为版本，旧版保留历史）、**37 条 chunk 行**（legacy 切分，单空间、小数据集，结论不外推大数据量）；固定 10 题 `scripts/performance/questions-s7.json`（dev `bag-001..bag-010`，全部合成政策题，LIVE 用前 5 题）。
- 配置：`retrieval=hybrid`、`rerank=off`、`chunking=legacy`、`topK=5`、`cache.enabled=false`、`prompt-store-enabled=false`、`temperature=0`、stub max-tokens=256；压测期 `com.kbqa.observability.http/qa=WARN`；ask 场景 `hikariMaximumPoolSize=24`（见 §4）。
- 工具：k6 **v0.54.0**（windows/amd64；`target/tools/k6/k6.exe`，不提交二进制；zip sha256 `B1B1221C31B82F81B95F67C0041C8067C9CF49017B0EB05ECAAFD05F330A2DAC`，manifest 另记录二进制 sha256）。
- 原始样本：k6 `--out json` 全量仅临时写 `target/s7b-tmp/`；解析为逐请求紧凑样本（`timeMs/durationMs/status`，含全部失败请求），按 D-08 补记以 `.jsonl.gz` 入库（`raw/*.jsonl.gz`，共 18 个文件：search/ask 各 3 档×3 轮，失败首轮另存）。分位由逐请求样本 nearest-rank 重算。
- manifest：`manifest-search.json` / `manifest-ask.json` 记录 gitSha、未提交 diff hash、语料 manifest/题目文件 sha256、文档/chunk 数、配置、k6/测试代码 sha256、连接池、结束时间等；`live/manifest-live.json` 记录 LIVE 预算与参数。未提交 diff hash 在两次场景运行间因连接池修复而不同，属预期并已在 manifest 明示。

## 3. 正式结果（stub 轮，全部 gate 通过）

### 3.1 检索 only（search）

| 档位 | 合并样本 | 错误率 | P50 ms | P95 ms | P99 ms | 冻结 P95/P99 上限 | 轮次 gate |
|---|---:|---:|---:|---:|---:|---:|---|
| c=1 | 11 259 | 0.0000 | 4.23 | 6.91 | 12.79 | 300 / 600 | 3/3 通过 |
| c=5 | 72 451 | 0.0000 | 3.78 | 5.89 | 7.47 | 600 / 1200 | 3/3 通过 |
| c=10 | 100 478 | 0.0000 | 5.57 | 8.03 | 10.29 | 1200 / 2400 | 3/3 通过 |

- 吞吐（发起/秒，按 20s 稳态）：c=1 轮次 144.4/201.4/217.1；c=5 1128.4/1252.8/1241.4；c=10 1713.0/1686.2/1624.6。
- 冷启动探针（c=1 第 1 轮首 10 个请求，ms）：`1071.70, 106.42, 145.78, 87.92, 63.91, 44.52, 43.03, 41.84, 49.87, 38.61`；首个请求 ~1.07s（JIT/首次路径），随后迅速收敛；第 2/3 轮（warm）无此尖峰。c=5/10 第 1 轮首 10 个请求均为个位数 ms。
- 说明：检索 only 不经过 LLM，无嵌套事务；数据仅 37 chunk，内存向量检索 + H2 词法检索，吞吐/延迟不代表大语料或远程向量库。

### 3.2 问答 stub（ask，端到端）

固定模型 stub 返回固定短回答 `[1]`，因此 HTTP 2xx 性能口径成立；本场景覆盖安全过滤、Controller、`@Transactional` 问答、检索、Prompt、网关、stub 模型、引用校验、claim/信任、消息/引用/配额/用量落库。

| 档位 | 合并样本 | 错误率 | P50 ms | P95 ms | P99 ms | 冻结 P95/P99 上限 | 轮次 gate |
|---|---:|---:|---:|---:|---:|---:|---|
| c=1 | 1 919 | 0.0000 | 29.17 | 38.15 | 49.71 | 1000 / 2000 | 3/3 通过 |
| c=5 | 5 502 | 0.0000 | 49.36 | 88.64 | 100.89 | 2000 / 4000 | 3/3 通过 |
| c=10 | 3 012 | 0.0000 | 194.80 | 338.17 | 382.51 | 4000 / 8000 | 3/3 通过 |

- 每轮明细（n / P50 / P95 / P99 / rps）：c=1 r1 646/26.2/41.66/57.54/32.3，r2 696/28.35/35.52/44.04/34.8，r3 577/30.99/39.15/50.0/28.8；c=5 r1 2424/40.05/55.05/69.53/121.2，r2 1744/53.14/76.85/90.07/87.2，r3 1334/71.02/98.64/111.77/66.7；c=10 r1 1137/172.86/284.09/313.54/56.8，r2 998/199.19/326.83/355.68/49.9，r3 877/225.06/369.2/409.66/43.8。
- 冷启动探针（c=1 第 1 轮首 10 个请求，ms）：`1820.04, 93.75, 100.24, 78.48, 63.04, 63.94, 61.45, 56.16, 63.28, 58.58`；首个请求含首次事务/路径初始化 ~1.82s，warm 轮显著下降；c=5/10 第 1 轮首 10 个请求为 23–67 ms（无冷尖峰，因首轮前已有 warmup）。
- 观察：c=10 下 P50/P95 随轮次略升、吞吐从 56.8 降到 43.8 rps，说明写库（消息/引用/claim/配额/用量）+ H2 单实例写竞争是主要扩展限制；虽满足冻结阈值，但不是生产容量结论。经 §4 修复后错误率 0、无 30s 长尾。

## 4. 首轮失败、根因定位与修复（阈值未改）

- **失败证据**：`failure-attempt-1/` 保留首次 ask 完整运行（results/manifest/raw/日志）。ask c=10 第 1 轮 P99=30 158 ms、第 2 轮 P99=30 098 ms（超 8000 ms），第 3 轮 P99=333 ms 通过；P95≈280–307 ms、错误率 0。每轮有 10 个请求同时卡 ~30.1s 后几乎同时以 HTTP 200 返回。
- **诊断**：针对性复现（`target/s7b-diag`，c=10，5s 稳态）捕获日志：`HikariPool-1 - Connection is not available, request timed out after 30014ms (total=10, active=10, idle=0, waiting=0)`。
- **根因**：`KbQaService.ask` 外层 `@Transactional` 全程持有 1 条连接；`UsageRecorder.record` 为 `REQUIRES_NEW`（S6 要求独立事务，不能改为加入外层）需第 2 条连接。默认 Hikari 池 10 在并发 10 时需要 20 条连接 → 池耗尽，等待 `connectionTimeout=30000ms` 超时；`UsageRecorder` 按设计吞异常不影响回答，于是表现为 HTTP 200 但尾延迟 30s、用量可能漏记。
- **修复**：`application.yml` 增加 `spring.datasource.hikari.maximum-pool-size: ${DB_MAX_POOL_SIZE:24}`（≥2×D-08 并发上限 10 + 余量）；S7-B 测试上下文显式同值并写入 manifest；S6 事务传播/幂等/计费不变量与既有测试不改；D-08 全部阈值未改。已追加 [load-test-plan §7](../stages/s7-performance-ci/performance/load-test-plan.md) 变更登记。
- **重测**：按原协议重跑 ask c=1/5/10 各 3 轮，全部通过（§3.2）；失败首轮保留不删。
- **残余**：并发若继续增大超过池/2 仍会复现；生产 MySQL 需按 2×并发配置池并评估把用量落库移出外层事务，避免长事务持连接。

## 5. LIVE 小样本（单独报告，预算门通过）

- 输入：前 5 题（bag-001..005）；主 `deepseek-v4-pro`、备 `deepseek-v4-flash`（未触发备用，5/5 均主模型）；`temperature=0`、`max-tokens=512`；1 预热（丢弃延迟、计入费用）+ 5 测量请求，1 VU 串行；请求带 `X-Request-Id`，用量按 `<requestId>:llm-` 汇总。
- 结果：

| 项 | 值 |
|---|---|
| HTTP 200 / QA 状态 | 5/5 HTTP 200；5/5 `ANSWERED`（statusReason 空） |
| 错误率 | 0.00（上限 0.20） |
| P50 / P95（n=5，nearest-rank） | 2 150 ms / 3 490 ms（延迟无硬 SLO，仅报告） |
| 单请求延迟 | 2 076 / 2 065 / 2 150 / 3 175 / 3 490 ms |
| Token（测量 5 题） | prompt 6 762，completion 737（合计 7 499） |
| 引用数 | 每题 5 条（未在 LIVE 轮重算引用有效率，S4/S6 已有校验链路证据） |
| 费用（测量） | 80 757 微元 = 0.080757 元 |
| 费用（预热） | 13 311 微元 = 0.013311 元 |
| 总花费（含预热） | **94 068 微元 = 0.094068 元** |
| 单请求最高费用 | 18 252 微元 = 0.018252 元（≤0.20 元上限） |
| 预算 | 本轮 ≤1.00 元，安全线 0.80 元未触及；D-07 修复（`costUnknown=false`）满足 |

- 预算账：用户批准的 S6 新增 5.00 元独立预算，累计 S6 0.655591 元 + S7 LIVE 0.094068 元 = **0.749659 元**，余额约 4.25 元；旧账（13.505881 元 / 15 元）不混入。
- 局限：n=5、外部依赖波动、单轮串行，不外推容量/质量；延迟含真实外部模型调用，不与 stub 数字合并。

## 6. 验收判定（S7-B 批次）

| 断言 | 本批判定 | 依据/缺口 |
|---|---|---|
| S7-AC-01 Trace 可关联 | PASS（承 S7-A） | — |
| S7-AC-02 指标看板可解释 | 部分（承 S7-A） | 待 S7-C Grafana 查询与故障演示 |
| S7-AC-03 协议与隔离可重跑 | **PASS** | D-08 冻结；k6 脚本、固定题目文件、manifest 每轮记录；失败/修复/重测可复跑；全合成数据、进程级隔离 |
| S7-AC-04 性能报告完整 | **PASS** | stub/LIVE 分开；cold/warm 分开；P50/P95/P99 nearest-rank 由逐请求原始样本重算；失败首轮保留；阈值测量前冻结未改；范围/机器/预算/成本齐备 |
| S7-AC-05 CI 能阻断回归 | 未开始（S7-C） | 外部分支保护无远端授权，只能交付步骤并保持未完成 |
| S7-AC-06 核心收尾与复现 | 未开始（S7-C） | 依赖 S0–S7 全通过；S4-AC-05 人工抽检仍待用户本人确认 |

## 7. 回归与现场

- 全量回归（默认跳过 `S7BLoadTest`/`S7BLiveSampleTest`，不记通过）：**469 项，0 失败，0 错误，16 跳过**，见 [full-suite.txt](full-suite.txt)；`eval/**` 已恢复零改动。
- 产物：`manifest-{search,ask}.json`、`results-{search,ask}.json`、`raw/*.jsonl.gz`（k6 控制台 `.log` 被仓库 `.gitignore` 忽略，不入库；结构与摘要见 results/manifest）、`run-{search,ask}.txt`、`prometheus-after-{search,ask}.txt`、`live/live-summary.json`、`live/manifest-live.json`、`failure-attempt-1/**`、`k6-version.txt`。
- 现场：分支 `v1-s1-corpus-eval`，base `c91164d`；LIVE 费用 0.094068 元；未 push/merge/tag/deploy；未连接在用库/卷。
- 状态：READY_TO_COMMIT（S7-B 完成；下一步 S7-C：CI 门禁与故意失败证据、Grafana/故障演示、核心证据索引；S7 若因 AC-05 外部项或 S4-AC-05 人工项未满足，停在 S7 登记阻塞，不自行进入 S8）。

## 8. S7-C 复核补充：资源/分阶段/Token/成本快照与 AC-04 口径修正

数据来自 S7-B 正式运行结束时的真实 Prometheus 快照（`prometheus-after-search.txt` / `prometheus-after-ask.txt`，包含该场景全部轮次与预热窗口的累计值；非额外运行）。

| 指标 | search 场景 | ask（stub 端到端）场景 |
|---|---:|---:|
| `process_cpu_usage`（抓取时进程 CPU，0–1） | 0.0634 | 0.0566 |
| JVM heap used（Eden + Old + Survivor） | 142.6 + 85.05 + 2.51 = 230.2 MB | 220.2 + 196.9 + 27.6 = 444.7 MB |
| `jvm_threads_live_threads` | 33 | 34 |
| minor GC 次数（`jvm_gc_pause_seconds_count`） | 2 624 | 749 |
| `kb_index_job_total{status=created/succeeded}` | 16 / 16 | 16 / 16 |
| `kbqa_request_total` | 未产生（search 接口不经过 KbQaService） | 11 324（全部 `CLARIFY/MISSING_CONDITION`，stub 固定回答触发） |
| 阶段平均（sum/count，ms） | 无（同上） | total 83.4；llm 62.5；trust 15.7；retrieval 3.59；citation 0.0025；prompt 0.0；rewrite 0.0 |
| 阶段最大（ms） | 无 | total 493；llm 453；trust 58；retrieval 12；citation 4；prompt/rewrite 0 |
| `llm_token_total` | 无模型调用 | prompt 1 132 400；completion 339 720 |
| `llm_cost_micros_total` | 0（无模型调用） | 4 982 560 微元 = 4.982560 元（**stub 按真实单价估算的虚拟成本，不是真实支出；stub 实际费用 0 元**；真实 LIVE 支出见 §5 的 0.094068 元） |

- 吞吐口径：错误率 0，因此发起 QPS = 成功 QPS = §3 表中 `throughputRps`（单轮请求数 / 20 s 稳态）。
- **Qdrant 条件未测**：D-08 冻结的存储条件是内存向量库（`agent.storage.vector-store=memory`），机器上没有可用的 Qdrant 实例/镜像，也没有启动或连接在用 Qdrant 的授权，因此本报告不含 Qdrant 延迟/资源数字；`search` 端到端为内存向量检索 + H2 BM25，不代表 Qdrant 部署性能。
- **AC-04 口径修正（S7-C 按 spec 全表复核）**：P50/P95/P99、发起/成功 QPS、错误率、CPU/内存、分阶段耗时/Token/成本、冷热/stub/LIVE 分开、原始样本与 nearest-rank 重算、失败保留与阈值未改均已具备；唯 Qdrant 条件未测。故 S7-AC-04 从 CP-069 的 PASS 调整为**部分（除 Qdrant 条件外的子项通过）**，旧记录不改写，以 CP-070 为准。
