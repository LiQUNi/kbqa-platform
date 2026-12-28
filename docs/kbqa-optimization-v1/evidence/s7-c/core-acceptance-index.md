# 核心验收索引与复现记录（S7-AC-06 证据，2026-12-28）

本索引对应 S0–S7 强制断言、普通账号流程、已测 SHA/数据/配置与证据位置。**实时状态以 [ledger](../../ledger.md) 最新检查点为准**；本文件不把任何未满足/跳过项写成通过。

## 1. 阶段与断言状态总览

| 阶段 | 断言与判定 | 证据/参考 |
|---|---|---|
| S0 | AC-01~06 在限定范围内 PASS（含 5 项授权修复后复验；KI-06 等未修项阻断安全签收的说明保留） | ledger CP-011 附近/阶段表、`evidence/s0/**` |
| S1 | AC-01/03/05/06 PASS（限定演示语料/自动化范围）；**AC-02/04 部分覆盖、不记通过**（逐题人工复核属用户本人，用户已查看 7/179，AI 自查不冒充人工） | ledger CP-019~CP-030、`eval/review-record.md`、`eval/dataset-card.md` |
| S2 | AC-01~06 PASS（真实组件证据与遗留 `ProtocolBaselineRunTest` 重写提示见 ledger） | ledger CP-035、`evidence/s2/**` |
| S3 | 阶段按 spec/plan 收尾完成 | ledger CP-035 后 S3 检查点、`evidence/s3/**` |
| S4 | AC-01/03/04/06 PASS（S4-D 补齐后）；AC-02 自动证据补齐；**AC-05 部分（人工抽检待用户本人）→ S4 未全通过** | ledger CP-050、CP-063/064、`evidence/s4-d/report.md`、`eval/answer-quality-report.md` |
| S5 | AC-01~06 PASS（并发/共享 Key/单实例限流等残余风险见报告） | ledger CP-057、`evidence/s5/**` |
| S6 | AC-01/02/03/05/06 PASS（AC-06 由 S6-D LIVE 30 题主备对比补齐）；AC-04 PASS（关闭路径，真实阈值校准仍缺） | ledger CP-060/062/066、`evidence/s6-ac06/report.md`、`evidence/s6-c/report.md` |
| S7 | AC-01 PASS；AC-03 PASS；**AC-02 PASS**（S7-D 补上 Grafana 数据源/看板/`/api/ds/query` 实测与截图；D-1/D-2 已修复/结案）；**AC-04 PASS（限定条件）**（S7-D 补上 Qdrant 条件：本地确定性 embedding stub + 32 点全扫，阈值未改）；**AC-05 PASS**（规则集 `main-protection` 活动、两个必需检查逐字匹配且已为绿，截图证据）；**AC-06 未完成**（S1-AC-02/04 人工复核 7/179、S4-AC-05 人工抽检待用户本人） | 本目录 `report.md`、`../s7-a/report.md`、`../s7-b/report.md`、`../d1-d2/report.md`、`../s7-d/report.md`、`../s7-d/branch-protection/`、`ledger.md#cp-080` |

## 2. S7 断言到证据/复现命令

| 断言 | 关键证据 | 复现命令/位置 |
|---|---|---|
| S7-AC-01 | `evidence/s7-a/{qa-trace-one-line.json,trace-sample.jsonl,http-access-log.jsonl,prometheus-metrics.txt}` | `.\mvnw.cmd -B "-Dtest=S7ATraceObservabilityTest" test` |
| S7-AC-02 | `evidence/s7-a/prometheus-metrics.txt`、`evidence/s7-c/fault-and-dashboard-queries.json`、`evidence/s7-d/grafana/{dashboard.png,dashboard.json,queries.json}`、`dashboard-guide.md` §4.1 | `.\mvnw.cmd -B "-Dtest=S7CFaultMetricsTest" "-Ds7.fault=true" test`；Grafana：`.\mvnw.cmd -B "-Dtest=S7DGrafanaDashboardTest" "-Ds7d.grafana=true" "-Ds7d.grafana.base-url=http://127.0.0.1:13917" "-Ds7d.grafana.password=<临时口令>" test` |
| S7-AC-03 | `stages/s7-performance-ci/performance/load-test-plan.md`（D-08、§8 补充条件）、`scripts/performance/{k6-load.js,questions-s7.json}`、`evidence/s7-b/manifest-*.json`、`raw/*.jsonl.gz` | k6 v0.54.0 + `S7BLoadTest`（`-Ds7.load=true`，`s7.b.scenario=search|ask`，`tiers=1,5,10`，`rounds=3`） |
| S7-AC-04 | `evidence/s7-b/{report.md,results-search.json,results-ask.json,raw/*.jsonl.gz,manifest-*.json,live/live-summary.json}`、失败保留 `failure-attempt-1/`；报告 §8 资源/阶段/Token/成本；**Qdrant 条件**：`evidence/s7-d/qdrant-condition/{manifest-search.json,results-search.json,raw/*.jsonl,prometheus-after-search.txt}` | 同上 + `S7BLiveSampleTest`（`-Ds7.live=true`，5 题+1 预热，预算 ≤1.00 元）+ `S7DQdrantRetrievalTest`（`-Ds7d.qdrant=true`，需隔离 Qdrant） |
| S7-AC-05 | `.github/workflows/ci.yml`、`scripts/ci/{required-tests.txt,check-required-tests.py,check-required-tests.ps1}`、`evidence/s7-c/{ci-gate-pass.txt,mutants/*}`、`evidence/s7-d/branch-protection-checklist.md`、`evidence/s7-d/branch-protection/{ruleset-name-status.png,rules-branch-review.png,required-checks.png}`、`evidence/s7-d/ci-run-main-green.md` | 全量 `.\mvnw.cmd -B test` 后 `powershell -File scripts/ci/check-required-tests.ps1`；外部规则集 `main-protection`（活动，目标 main，必需检查 `Build & Test (JDK 21)` + `Required Regression Gate (...)`，合并前必须 PR、阻止强推、限制删除）由仓库管理员配置，证据为界面截图（无 API JSON，见台账 CP-080 口径说明） |
| S7-AC-06 | 本索引、各阶段报告与 ledger、S7-C 报告 §4/§5/§6 | 见各阶段报告与 commit/ledger 检查点 |

## 3. 数据、公式与预算追溯

- **语料/题目**：S1 冻结 16 篇模拟文档（`data/corpus-manifest.json`，hash 写入 S7-B manifest）；负载固定 10 题 `scripts/performance/questions-s7.json`（dev `bag-001..bag-010`，全部合成/模拟）；S6 LIVE 对比用 dev 分层固定 seed 20261228 的 30 题（`evidence/s6-ac06/sample.json`）。全部为模拟/合成或获准公开语料，无真实客户数据。
- **性能公式**：P50/P95/P99 = 逐请求稳态样本升序第 `ceil(p*n)` 项（nearest-rank，失败/超时保留在样本与分母）；错误率 = 1 − HTTP 2xx/总数；QPS = 稳态样本数 / 20s（错误率 0 时发起=成功）；stub 轮费用为按真实单价的估算（非支出），LIVE 轮费用来自 `llm_usage_record.costMicros` 且 `cost_unknown=false`。
- **预算实账**：新增 5.00 元（用户 2026-12-28 批准，独立于旧账 13.505881/15 元）已用：S6-D 0.655591 元 + S7-B LIVE 0.094068 元 = **0.749659 元**，余额约 4.25 元；S7-C 无新增 LIVE 调用。
- **失败保留**：S7-B 首轮 ask c=10 30s 尾延迟失败（`evidence/s7-b/failure-attempt-1/`）保留；根因 Hikari 嵌套连接池耗尽，修复为 `maximum-pool-size=24`（`DB_MAX_POOL_SIZE` 可覆盖），阈值未改；失败/修复/重测均有记录。
- **跳过项**：默认全量 475 项中 19 跳过均在 `../s7-d/skipped-tests.txt` 解释（含 S7-D 新增的 `S7DQdrantRetrievalTest`、`S7DGrafanaDashboardTest` 默认跳过，其 opt-in 实跑证据见 `../s7-d/**`）；跳过不记通过。

## 4. 普通账号流程重放

- 普通用户（`user` 角色 JWT + `reader` 空间授权 + `X-API-Key`）经真实 HTTP 重放：
  - S7-A：上传→授权→提问→答案/引用/状态/用量/trace（`S7ATraceObservabilityTest`）；
  - S7-B：k6 以普通用户走 ask/search 全档位（`S7BLoadTest`）；LIVE 以普通用户走 5 题（`S7BLiveSampleTest`）；
  - S7-C：普通用户正常→主模型故障→全模型故障→恢复（`S7CFaultMetricsTest`）；
  - S4/S5/S6 既有测试继续覆盖拒绝/冲突/越权/注入/配额/降级路径；管理角色仅用于管理端点（如 Prometheus 抓取按设计需 ADMIN）。
- 发现并登记：全模型故障时普通用户收到安全降级话术（无堆栈/凭据）但状态曾被标 `ANSWERED`（D-1）；已由独立批次修复为 `ERROR/GENERATION_FAILED` 并经真实 HTTP 复验（[../d1-d2/report.md](../d1-d2/report.md)）。

## 5. 已知开放项（阻塞 S7 完成与进入 S8）

1. ~~S7-AC-05：远端分支保护配置未执行/无实证~~ 已关闭（CP-080）：仓库管理员创建规则集 `main-protection`（活动、目标 `main`、两个必需检查逐字匹配、合并前必须 PR、阻止强推、限制删除），证据为界面截图（[../s7-d/branch-protection/](../s7-d/branch-protection/)），**未取得 API JSON**，按截图口径登记；此后向 main 的直接 push 已被阻断，变更须走 PR。
2. ~~S7-AC-02：Grafana UI 实际查询未运行~~ 已补齐（S7-D）：隔离 Grafana 11.3.0 + 数据源健康检查 + 16 面板看板 + `/api/ds/query` 实测帧 + 截图；`error_ratio`/`llm_fallback_total`/`semantic_cache_total` 为空属预期（[../s7-d/report.md](../s7-d/report.md)）。D-2 结案说明保留：`increase()` 对窗口内新建序列会漏首个增量，判定改用累计计数（[../d1-d2/report.md](../d1-d2/report.md)）。
3. ~~S7-AC-04：Qdrant 条件未实测~~ 已补齐为**限定条件通过**（S7-D）：隔离 Qdrant + 本地确定性 embedding stub，阈值未改，全部 9 轮门禁通过；限定＝sim embedding、32 点全扫（`indexed_vectors_count=0`）、单实例 H2，不外推真实语义质量与生产规模（[../s7-d/report.md](../s7-d/report.md)）。
4. ~~D-1：网关降级响应状态误标 ANSWERED~~ 已修复并复验（`ERROR/GENERATION_FAILED`，保留安全话术，ERROR 历史不入上下文）。
5. 历史人工项：S1-AC-02/04 逐题人工复核（7/179）、S4-AC-05 人工抽检（用户本人）。

## 6. 代码/数据/配置版本对应

- S6-D 提交 `60eb0e6`（S6-AC-06 LIVE 30 题）；S7-A `c91164d`；S7-B `5e27834`（含 pool 修复与失败保留）；S7-C 在 `5e27834` 基础上提交工作流/门禁脚本/故障测试/本索引与报告（`82d3ea0`）；D-1/D-2 `294857a`；S7-D（AC-02 Grafana 留证、AC-04 Qdrant 限定条件）`b644b20`。
- 各次运行对应的未提交差异 hash、语料/题目/stub/k6 sha256 均写入 `manifest-{search,ask}.json` 与 `live/manifest-live.json`；S7-C 故障演示为本地 stub + Prometheus 2.55.1（无外部付费）。
