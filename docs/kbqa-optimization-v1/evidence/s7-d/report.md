# S7-D 报告：AC-04 Qdrant 条件补测、AC-02 Grafana 留证、AC-05 保护清单

- 批次：V1-S7-D（台账 CP-074 开工卡、CP-075 判定）
- 基线：分支 `v1-s1-corpus-eval`，HEAD `294857a`（D-1/D-2 修复后）
- 授权：用户 2026-12-28 明确要求补齐 S7 剩余验收，并选择
  “AC-04＝隔离 Qdrant + 本地 embedding stub”、“AC-05＝用户本人在 GitHub 网页配置”、“AC-02＝授权拉取并隔离运行 Grafana”。
- 本批**无 LIVE 模型调用、无外部付费**；只启动本批专属容器与该批次临时 Prometheus 进程，未触碰现有 `kbqa-qdrant`/`docker-compose.yml`/在用库。

## 1. 环境与隔离

| 组件 | 本批实际使用 | 隔离措施 | 批次后处置 |
|---|---|---|---|
| Qdrant | 镜像 `docker.m.daocloud.io/qdrant/qdrant:latest`（本地已有，未拉取） | 全新容器 `kbqa-s7d-qdrant-7f3a9c`，`127.0.0.1:18634`(REST)/`18635`(gRPC)，**无宿主卷**、初始集合为空 | 批次结束 `docker rm -f` 销毁 |
| Grafana | 镜像 `docker.m.daocloud.io/grafana/grafana:11.3.0`（本批拉取） | 全新容器 `kbqa-s7d-grafana-3c81b2`，`127.0.0.1:13917:3000`，临时数据卷；管理员口令随机生成只在命令行传入 | 批次结束 `docker rm -f` 销毁 |
| Prometheus | `target/tools/prometheus/prometheus-2.55.1.windows-amd64`（S7-B 下载，未入库） | 随机高位端口、独立 `target/` 数据目录；抓取用临时管理员 JWT 文件，测试结束即删除 | 测试进程退出 |
| embedding | 进程内本地 OpenAI 兼容 stub（字符二元组哈希向量，128 维） | 只在测试 JVM 内，`127.0.0.1` 随机端口 | 随测试进程结束 |
| 语料/题目 | S1 冻结 16 篇合成语料（`data/corpus-manifest.json`）、`scripts/performance/questions-s7.json` 固定 10 题 | 隔离空间 + 临时 H2 内存库 | 随进程销毁 |

> Grafana 容器开启了**匿名 Viewer**（仅该隔离实例，用于无凭据截图）；管理员基本认证同时可用。该配置不进入项目默认部署。

## 2. S7-AC-04：Qdrant 条件补测

### 2.1 协议对照（补充条件 vs D-08 冻结主结论）

| 项 | D-08 主结论（S7-B） | 本条件（S7-D） |
|---|---|---|
| 向量后端 | 内存词法向量库（`agent.storage.vector-store=memory`） | **Qdrant 容器**（`=qdrant`，`initialize-schema=true`） |
| embedding | 不涉及（内存库用词法余弦） | **本地确定性哈希 stub**（零费用，非真实语义 embedding） |
| 语料/题目 | 16 篇合成 / `bag-001..010` | 相同（manifest 与题目文件 sha256 均写入 manifest） |
| 并发档位 | 1 / 5 / 10 | 相同 |
| 预热/稳态/轮次 | 2s / 20s / 3 轮 | 相同 |
| 分位与阈值 | nearest-rank；检索档 P95/P99 = 300/600、600/1200、1200/2400 ms；错误率 ≤1% | **完全相同，未放宽** |
| chunking/retrieval/topK | legacy / hybrid / 5 | 相同（Qdrant 模式下 dense 侧走 gRPC 检索，BM25 侧同旧实现） |

> 结论口径：本条件是**补充条件**，只回答“Qdrant 后端下的检索链路是否可用且仍在冻结阈值内”，不改写 D-08 主结论，数值不得与内存库主结论混用。

### 2.2 结果（第二次修正后运行，`results-search.json`）

| 并发 | 稳态样本 | 错误率 | P50 | P95 | P99 | 阈值(P95/P99) | 门禁 |
|---|---|---|---|---|---|---|---|
| 1 | 2 820 | 0.00% | 15.98 ms | 30.52 ms | 49.28 ms | 300 / 600 | PASS（3/3 轮） |
| 5 | 12 298 | 0.00% | 24.51 ms | 32.56 ms | 38.85 ms | 600 / 1200 | PASS（3/3 轮） |
| 10 | 24 124 | 0.00% | 23.77 ms | 35.14 ms | 40.67 ms | 1200 / 2400 | PASS（3/3 轮） |

- 单轮明细（含冷启动首 10 请求）在 `results-search.json` 的 `tiers[].rounds[]`；逐请求紧凑样本在 `raw/search-c{tier}-r{round}.jsonl`（18 个文件，格式与 S7-B 相同；本批保留未压缩 JSONL）。
- 与内存库主结论（S7-B：c1 4.23/6.91/12.79、c5 3.78/5.89/7.47、c10 5.57/8.03/10.29 ms）相比，Qdrant 条件每请求多约 **11–20 ms 固定开销**：主因是每请求一次 embedding 往返（本地 HTTP stub）与 gRPC 检索，属该条件下的真实组成，不能直接外推为“Qdrant 比内存库慢 N 倍”。

### 2.3 “检索确实走 Qdrant”的不变量（本批新增断言）

- DB chunk 行数 37；**active（enabled）chunk 32**；Qdrant `points_count` **32**。测试断言 `enabledChunkRows == points_count`，因此：
  - 索引只承载 active 版本 chunk，被取代版本的历史行留在 DB 不进入索引（37→32 的差即 2 个被 v2 取代的版本）；
  - 若检索回退到内存库或漏写，点数不会等于 32，测试会失败。
- 集合状态：`status=green`、`points_count=32`、`indexed_vectors_count=0`。
  **`indexed_vectors_count=0` 必须如实说明**：32 点远低于 Qdrant `indexing_threshold=10000`，本条件实际是**全量扫描**而非 HNSW 图检索；本报告不外推为“生产规模 HNSW 性能”。

### 2.4 运行间差异（如实登记）

- 首次运行（10:37–10:41）与本次运行（10:49–10:54）同一协议，合并 P50 分别为：c1 15.74→15.98、c5 16.10→24.51、c10 15.34→23.77 ms。
- 首次运行被作废并覆盖的两个理由：① manifest 的 `gitSha` 采集有缺陷（`git rev-parse HEAD` 被当成单个参数 → 记录为错误文本）；② 当时尚未断言 `points_count == enabledChunkRows`，无法排除“检索未全部落库”。修正后重跑才是本批证据。
- 第二次运行期间与本批 Grafana 截图进程时间重叠（同机 CPU 竞争），c5/c10 的 P50 上升与该重叠一致；两轮都远低于阈值。**不宣称数值稳定，只声明在冻结阈值内通过。**

## 3. S7-AC-02：Grafana 看板查询留证

### 3.1 链路与产物

- Grafana **11.3.0**（隔离容器）→ 数据源 `KBQA-Prometheus-S7D`（`type=prometheus`，proxy，URL 为容器视角 `http://host.docker.internal:<port>`）→ 临时 Prometheus 2.55.1 抓取应用 `/actuator/prometheus`。
- 数据源健康检查：`/api/datasources/uid/kbqa-prom/health` 返回 `status: OK`。
- 看板：`kbqa-s7d`，标题“KBQA S7-D 指标看板（Grafana 实测）”，16 个面板，PromQL 与 [dashboard-guide](../../stages/s7-performance-ci/observability/dashboard-guide.md) 同一组；看板 JSON 见 `dashboard.json`。
- 查询执行路径：**Grafana `/api/ds/query`**（不是直连 Prometheus），逐面板 `instant` 查询，原始返回帧落在 `queries.json` 的 `queries[].raw`。
- 截图：`dashboard.png`（headless Chrome 打开看板 URL，`from=now-15m`，同一运行实例；截图窗口内 Prometheus 仍在运行）。

### 3.2 面板实测值（本批一次运行，3 次普通用户问答）

| 面板 | PromQL 要点 | 实测 |
|---|---|---|
| `request_rate_5m` | `sum(rate(kbqa_request_total[5m]))` | 0.00878 /s |
| `request_status_snapshot` | `sum by (status,reason)(kbqa_request_total)` | `{status=CLARIFY,reason=MISSING_CONDITION}` = 3 |
| `stage_avg_seconds` | 分阶段 sum/count | total 0.045 s、llm 0.0215 s、retrieval 0.006 s、prompt/citation/rewrite 0 |
| `stage_max_seconds` | `max by (stage)(..._max)` | total 0.954 s、llm 0.842 s、retrieval 0.051 s、trust 0.011 s、citation 0.007 s（7 条序列，0 值的 prompt/rewrite 为本次未耗时阶段） |
| `llm_call_counter_snapshot` | `sum by (model,outcome)(llm_call_total)` | `{model=deepseek-v4-flash,outcome=SUCCESS}` = 3 |
| `llm_token_rate` | `sum by (type)(rate(llm_token_total[5m]))` | prompt 0.813 /s、completion 0.181 /s |
| `llm_cost_micros_rate` | `sum(rate(llm_cost_micros_total[5m]))*3600/1e6` | 0.0111 元/小时 |
| `index_job_total` | `sum by (status)(increase(...[15m]))` | `{status=created}`=0、`{status=succeeded}`=0（索引在窗口起点前完成，`increase()` 口径限制，见 guide §2.1；序列存在但增量为 0，不据此推断“没有索引”） |
| `http_requests_rate` | Boot 自动指标，`uri` 为路由模板 | `{uri=/api/kb/spaces/{spaceId}/ask,status=200}` 0.00912 /s |
| `jvm_heap_used` / `process_cpu_usage` | JVM/进程 | 118.6 MB / 0.0097 |
| `error_ratio`、`llm_fallback_total`、`semantic_cache_total` | — | 空（本次运行无 ERROR、无降级、缓存默认关闭且 KB_QA prompt 命中 `skipped_sensitive`，与 S7-A/C 记录一致，不作为缺陷） |

> 面板为空是**真实结果**，不得为“凑满面板”而注入错误或开启缓存。

### 3.3 基数与关联检查

- 用本批落盘的 `/actuator/prometheus` 快照（[qdrant-condition/prometheus-after-search.txt](qdrant-condition/prometheus-after-search.txt)）检索标签名：`user_id`/`userId`/`conversation`/`request_id`/`question`/`chunk_id`/`document_id` 命中 **0** 次；唯一的 `spaceId` 命中来自 Boot 自动指标的**路由模板** `uri="/api/kb/spaces/{spaceId}/search"`（字面量，不是真实空间 ID；Grafana 看板里同一形式为 `/ask` 模板）。
  说明：该快照来自检索档负载，检索档不进入 `KbQaService`，因此其中没有 `kbqa_*` 业务指标（`kbqa_*` 的有值证据看 `queries.json` 与 S7-A/C）。
- 指标→Trace 的关联方式沿用 [dashboard-guide §3](../../stages/s7-performance-ci/observability/dashboard-guide.md)：指标发现异常后按时间窗检索 `event=qa_trace` 日志，用 `requestId` 串起访问日志、用量 `trace_id`（前缀 `<requestId>:llm-`）与审计记录。

### 3.4 与 S7-C 的差异

- S7-C 只用 Prometheus HTTP API 执行同款 PromQL，**明确声明未运行 Grafana UI**；本批补上了 Grafana 实例、数据源健康检查、看板落库、`/api/ds/query` 查询帧与看板截图。
- 仍未做的：Grafana **告警规则**与展示渲染插件（`grafana-image-renderer`）；截图来自 headless 浏览器而不是 Grafana 自身图片渲染，报告按实际方式描述。

## 4. S7-AC-05：分支保护（交付清单，未完成）

- 已交付：[branch-protection-checklist.md](branch-protection-checklist.md)，含 required checks 名称（`Build & Test (JDK 21)`、`Required Regression Gate (security/version/cache/quality/dev)`）、网页步骤、API 留证命令与判定字段。
- 现状：远端 `https://github.com/LiQUNi/kbqa-platform.git` 的保护规则由用户本人在 GitHub 网页配置；未认证 API 返回 403 限流，本代理无法自证，批次内**未执行任何远端写操作**。
- 因此 S7-AC-05 仍为**未完成**；只有“故意失败演练（S7-C 已完成）”+“保护配置实证（待用户提供）”同时成立才可判通过。

## 5. 判定

| 断言 | 判定 | 依据 |
|---|---|---|
| S7-AC-02 指标看板可解释 | **PASS** | Prometheus 抓取（S7-A/C）+ Grafana 数据源健康/看板/`/api/ds/query` 实测值 + 截图（本批）+ 故障演示（S7-C，D-1/D-2 已修复/结案）；标签基数检查无用户级标签 |
| S7-AC-04 性能报告完整 | **PASS（限定条件）** | Qdrant 条件已在冻结阈值内实测（本批）；限定：本地确定性 embedding stub（非真实语义 embedding）、32 点小语料**全扫**而非 HNSW、单实例 H2；不证明真实 embedding 语义质量与生产规模表现 |
| S7-AC-05 CI 能阻断回归 | **未完成** | 门禁与故意失败演练已具备；外部分支保护无实证（待用户配置并留证） |
| S7-AC-06 核心收尾与复现 | **未完成** | S0–S7 未全通过：S7-AC-05 未完成、S1-AC-02/04 人工复核 7/179、S4-AC-05 人工抽检待用户本人 |

**S7 阶段结论不变：不完整通过，阻塞，不进入 S8。** 本批只把 AC-02 补齐为通过、把 AC-04 从“部分”推进为“限定条件通过”。

## 6. 复现命令

```powershell
# 1) 隔离 Qdrant（无宿主卷，随机高位端口；批次后删除）
docker run -d --name kbqa-s7d-qdrant-7f3a9c -p 127.0.0.1:18634:6333 -p 127.0.0.1:18635:6334 docker.m.daocloud.io/qdrant/qdrant:latest

# 2) Qdrant 条件检索压测（约 5 分钟，零费用）
.\mvnw.cmd -B test -Dtest=S7DQdrantRetrievalTest "-Ds7d.qdrant=true" "-DfailIfNoTests=false"

# 3) 隔离 Grafana（匿名 Viewer 仅用于截图；口令随机且不落库）
docker run -d --name kbqa-s7d-grafana-3c81b2 -p 127.0.0.1:13917:3000 `
  -e GF_SECURITY_ADMIN_PASSWORD=<本次随机口令> -e GF_AUTH_ANONYMOUS_ENABLED=true `
  -e GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer docker.m.daocloud.io/grafana/grafana:11.3.0

# 4) Grafana 留证（内部会起临时 Prometheus；结束时创建 target/s7d-grafana/release.flag 结束截图窗口）
.\mvnw.cmd -B test -Dtest=S7DGrafanaDashboardTest "-Ds7d.grafana=true" `
  "-Ds7d.grafana.base-url=http://127.0.0.1:13917" "-Ds7d.grafana.password=<同一口令>" "-DfailIfNoTests=false"
```

## 7. 现场、预算与清理

- 本批 LIVE 调用 **0 次**，新增费用 **0 元**；新增 5 元预算余额仍约 4.25 元（旧账 13.505881/15 元独立）。
- 未 push / merge / tag / release / deploy；未连接在用库、在用卷、在用容器。
- 容器与临时凭据：Grafana 容器已在批次内删除；Qdrant 容器在压测与断言完成后删除；Prometheus 临时进程随测试退出，抓取用 JWT 文件由测试删除；Grafana 随机口令只存在于本机临时文件与命令行，未写入任何入库文件。

## 8. 残余与开放项

1. **真实 embedding**：Qdrant 条件用的是确定性哈希 stub，`bge-m3` 等真实 embedding 下的延迟与召回仍未测（需付费 provider 与预算授权）。
2. **规模化检索**：32 点全扫，未验证 HNSW 图在实际语料规模下的 P95/P99。
3. **索引侧成本**：Qdrant 条件只压检索，未压“上传→索引”吞吐。
4. **S7-AC-05**：等待用户提供分支保护证据（见清单 §3）。
5. **人工项**：S1-AC-02/04 逐题人工复核（7/179）、S4-AC-05 人工抽检，仍须用户本人完成。
