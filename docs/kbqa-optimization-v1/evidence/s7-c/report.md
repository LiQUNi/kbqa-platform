# S7-C 报告（S7 收尾）：CI 门禁、故意失败演练、Prometheus 故障演示与验收索引

对应 [S7 plan](../stages/s7-performance-ci/plan.md) S7-C、[S7 spec](../stages/s7-performance-ci/spec.md) S7-AC-02/05/06。状态以 [ledger CP-070](../ledger.md#cp-070) 为准。

## 1. 触发、授权与工作卡

- 触发：CP-069（S7-B `5e27834`）后执行 S7-C；用户授权“S7完整完成后自动进入S8”，S7 存在必选未满足时按规则停在本阶段登记阻塞，不自行进入 S8。
- 允许文件：`.github/workflows/ci.yml`、测试 job 配置（新增 `scripts/ci/{required-tests.txt,check-required-tests.py,check-required-tests.ps1}`）、本命名空间证据索引与最终报告、`evidence/s7-c/**`、台账与 README 锚点。
- 白名单外必要补充（工作卡记录）：
  - `S7CFaultMetricsTest`：为满足 S7-AC-02“故障演示”并实测看板 PromQL，新增真实 Prometheus 进程 + stub 故障注入集成测试（默认条件跳过，`-Ds7.fault=true` 运行）；不修改任何业务行为。
  - `evidence/s7-b/report.md` 追加 §8：用 S7-B 真实 Snapshot 补齐 CPU/内存、分阶段、Token/成本报告项，并按 spec 全表把 AC-04 口径修正为部分（Qdrant 条件未测）。
- 排除：未修改 S4/S5/S6 业务判定、未启用缓存、未连接/启动在用库/容器、未 push/merge/tag/deploy、未配置远端分支保护（无远端授权）。

## 2. CI 门禁改造与实测

### 2.1 工作流（`.github/workflows/ci.yml`）

- `build-and-test`（JDK 21）：secret scan（gitleaks）→ `./mvnw -B verify`（全量单测/真实组件关键集成/版本/权限/cache/质量/Dev 固定抽样）→ **始终上传** `target/surefire-reports` 与构建产物。
- `regression-gate`（新增，`needs: build-and-test`）：下载 surefire 报告，运行 `python3 scripts/ci/check-required-tests.py target/surefire-reports scripts/ci/required-tests.txt 400`：
  - 20 个必选类覆盖：安全过滤/JWT/管理员边界（4）、权限矩阵与反例/审计/注入（5）、版本状态机（1）、语义缓存（2）、S4 信任/反例/端到端故障/质量事实集（4）、S6 韧性（1）、Dev 固定评测（`ProtocolBaselineRunTest`、`S3AblationDevTest`）（2）、权限单测（1）；
  - 任一类**缺失**、`tests<=0`、`failures/errors>0` 或 **`skipped>0`** 即退出码 1；同时要求报告总测试数 ≥400，防止回退时静默裁剪/skip；`needs` 保证测试 job 失败时门禁 job 不通过。
- 本地等价 runner：`scripts/ci/check-required-tests.ps1`（同逻辑，供 Windows 验证）。在 S7-C 全量回归报告上实测：`required=20 total_tests_in_reports=470 min_total=400 RESULT=PASS`（清理旧 surefire 报告后全量 470 与门禁统计一致），见 [ci-gate-pass.txt](ci-gate-pass.txt)。

### 2.2 故意失败（隔离 worktree，版本/权限/cache/质量反例）

在 `target/s7c-mutant-wt` 创建 `git worktree add --detach HEAD`（base `5e27834`），逐项注入单一变异、运行对应必选测试与本地门禁后立即 `git restore`，最后移除 worktree（无分支/无提交/主工作区未受影响）。原始输出见 `mutants/*.txt`。

| 反例 | 变异（仅隔离 worktree） | 必选测试结果 | 门禁结果 |
|---|---|---|---|
| 权限 | `PermissionService.canRead` 对显式 `denied` 返回 true | `PermissionServiceTest`：10 跑 2 失败（`deniedMemberCannotDiscoverOrRead`、`deniedMemberOfPublicSpaceIsStillBlocked`） | FAIL |
| 版本 | `VersionActivationService.activate` 跳过 `expectedGeneration` CAS 校验 | `S2VersionStateMachineTest`：7 跑 1 失败（`staleWorkerCannotOverrideNewerGeneration` 未抛冲突） | FAIL |
| 缓存 | `SemanticCacheService.lookup` 忽略相似度阈值 | `SemanticCacheServiceTest`：11 跑 1 失败（`lookupReturnsEmptyWhenSimilarityIsBelowThreshold`） | FAIL |
| 质量/引用 | `AnswerTrustEvaluator.evaluate` 忽略非法引用 | `AnswerTrustEvaluatorTest`：10 跑 1 失败（`fakeChunkIdIsError`） | FAIL |

- 说明：首次权限变异用 `S5PermissionMatrixTest` 跑出 12/12 通过（该套件未覆盖 denied 直读），随后改用必选清单中的 `PermissionServiceTest` 成功红灯；说明必选清单同时保留单元与集成层必要，且 S5 矩阵对 denied 的覆盖存在加固空间（登记后续）。

### 2.3 外部分支保护（S7-AC-05 未完成项）

- 当前无远端仓库写/管理授权，**未**执行 push 或配置远端分支保护，也没有外部保护配置实证；按 S7 spec“仓库分支保护的外部配置若无授权只能交付步骤并保持对应验收未完成”。
- 交付步骤（需仓库管理员在 GitHub 执行，未执行勿记通过）：
  1. Settings → Branches → Add branch protection rule（或 ruleset）保护 `main`；
  2. Require status checks to pass before merging，勾选 `Build & Test (JDK 21)` 与 `Required Regression Gate (security/version/cache/quality/dev)`，开启 Require branches up to date / Require conversation resolution；
  3. 禁止 force push/直接 push（Restrict who can push / Require linear history 按团队策略）；PR 合并前由 CI 两个 job 全绿；
  4. 保存后截取保护配置页或用 `gh api repos/<owner>/<repo>/branches/main/protection` 留证并存档，再回填 S7-AC-05。
- 因此 S7-AC-05 保持**未完成（部分：CI 脚本/工作流与本地等价红灯已实测；外部保护配置无实证）**。

## 3. 故障演示与看板 PromQL 实测（S7-AC-02 证据）

测试 `S7CFaultMetricsTest`（`-Ds7.fault=true`）启动真实应用（RANDOM_PORT）+ 进程内 OpenAI stub（可切换 `ok`/`primary-fail`/`all-fail`），并启动真实 **Prometheus 2.55.1**（`target/tools/prometheus`，1s 抓取，Bearer=临时管理员 JWT，配置/凭据仅写 `target/s7c-prom/` 并在结束时删除），执行 4 个阶段请求后直接经 Prometheus HTTP API 运行 13 条看板同款 PromQL，落盘 [fault-and-dashboard-queries.json](fault-and-dashboard-queries.json)。

| 阶段 | 输入/故障 | HTTP | QA 状态 | 观察 |
|---|---|---:|---|---|
| 正常 | stub ok | 200 | `CLARIFY/MISSING_CONDITION`（stub 固定回答触发） | 调用成功 |
| 主模型故障 | 仅 `deepseek-v4-pro` 返回 500 | 200 | `CLARIFY/MISSING_CONDITION` | 自动降级到 `deepseek-v4-flash` 成功；`llm_fallback_total`≈1.075；`llm_call_total{derived model=pro,outcome=ERROR}`≈1.075 |
| 全模型故障 | 所有 chat 请求 500 | 200 | **`ANSWERED`（无 reason）** | 返回降级话术“当前模型服务繁忙，请稍后重试。”但状态被标 ANSWERED（见缺陷 D-1）；`llm_call_total{model=none,outcome=DEGRADED}` 查询值=0（见 D-2）；`error_ratio` 无数据 |
| 恢复 | stub ok | 200 | `CLARIFY/MISSING_CONDITION` | 调用恢复成功 |

PromQL 实测摘要（时刻快照，见 JSON 原文）：`kbqa_request_total` 有 CLARIFY/MISSING_CONDITION 与 ANSWERED/NONE 两组；`stage_avg_seconds` 有 citation/llm/prompt/retrieval/rewrite/total/trust 全部 7 段；`llm_call_by_outcome` 含 SUCCESS/ERROR/DEGRADED 序列；`llm_fallback_total` 有值；`llm_token_total` prompt/completion 有速率；`llm_cost_micros_total` 有速率；`semantic_cache_total` 当前无数据（D-07 缓存关闭，符合指南说明）；`kb_index_job_total` 序列存在（窗口内 increase=0，上传在抓取前完成）；`http_server_requests_seconds_count{uri="/api/kb/spaces/{spaceId}/ask"}` 有值；`jvm_memory_used_bytes{area="heap"}`、`process_cpu_usage` 有值。无任何查询返回非 success。

### 3.1 本轮新发现缺陷（未在 S7-C 改业务，登记为开放项）

- **D-1（质量/状态，S4 相关）**：全模型故障时网关返回降级话术（`ROUTE_DEGRADED`），`KbQaService` 未将其识别为生成失败，信任评估因“无数字 claim”走 `ANSWERED`，导致用户看到“模型服务繁忙”但系统状态是已验证答案。现有 S4 故障测试覆盖的是网关抛异常路径，未覆盖降级返回路径。修复涉及 S4 业务判定（需单列批次并重验 S4/S6 相关证据），本轮不改，**阻塞“失败/降级安全”相关结论**。
- **D-2（指标口径待查）**：全模型故障走了 `ModelGatewayImpl` 全候选失败分支，但查询时刻 `llm_call_total{model="none",outcome="DEGRADED"}` 为 0（ERROR 序列有值、`llm_fallback_total` 有值）。可能为 `recordMetrics` 降级路径/抓取窗口问题，需在后续独立排查并确认降级面板可靠；当前面板若只看 DEGRADED 会漏报。
- **D-3（已有，S7-A 登记）**：KB_QA `usableCache` 检查拼接后 prompt 含“不得”，缓存恒 `skipped_sensitive`（缓存默认关闭，不影响现网）。
- **D-4（观测栈范围）**：未运行 Grafana UI（本机无 Grafana，未安装）；已用真实 Prometheus HTTP API 执行与看板一致的 PromQL 作为查询证据，不冒充 Grafana 截图；如需完整满足“Grafana 查询”文字证据，需允许安装/接入 Grafana 后补面板查询截图。

## 4. 核心流程重放与普通账号

- S7-A/B/C 的 HTTP 请求均使用普通 `user` 角色 + `reader` 空间授权（JWT + API Key），经真实安全过滤/Controller/服务/网关/信任/引用链路；未用管理员身份走问答，管理员 JWT 仅用于 `/actuator/prometheus`（管理端点按设计需 ADMIN）。
- 普通账号核心流程重放：S7-A（普通 reader 提问，答案/引用/trace/用量）、S7-B（普通 reader 经 k6 调 ask/search 共 24.4 万+ 请求，错误率 0）、S7-C（普通 reader 正常→故障→恢复）；S5 权限矩阵/反例与 S4 质量事实集在 CI 必选清单持续回归。
- 跨阶段状态以 `core-acceptance-index.md` 与 ledger 对应 CP 为准：S1-AC-02/04 人工逐题复核仍为部分覆盖（用户已查看 7/179，不记通过）、S4-AC-05 人工抽检待用户本人确认、S6-AC-04 真实缓存阈值校准仍缺（关闭路径通过）。

## 5. S7 最终判定（如实）

| 断言 | 最终判定 | 依据/缺口 |
|---|---|---|
| S7-AC-01 Trace 可关联 | **PASS** | S7-A 真实 HTTP+stub 样例 trace，日志/指标隐私断言通过 |
| S7-AC-02 指标看板可解释 | **部分** | Prometheus 抓取、13 条看板 PromQL 经真实 Prometheus 执行、故障演示完成；**Grafana UI 实际查询未运行**（D-4）；降级指标 DEGRADED=0 待查（D-2） |
| S7-AC-03 协议与隔离可重跑 | **PASS** | D-08 冻结、k6/题目/数据/manifest/隔离与第二轮重跑证据 |
| S7-AC-04 性能报告完整 | **部分** | P50/95/99、QPS、错误率、CPU/内存、阶段/Token/成本、冷热/stub/LIVE 分开、原始样本重算、失败保留与阈值未改均具备；**Qdrant 条件未测**（D-08 冻结为内存向量库，无可用 Qdrant 实例/授权） |
| S7-AC-05 CI 能阻断回归 | **部分/未完成** | 工作流门禁 + 4 类变异红灯 + 本地等价 PASS 已实测；**外部分支保护配置无实证**（无远端授权，已交付步骤）；`S5PermissionMatrixTest` 对 denied 覆盖有加固空间 |
| S7-AC-06 核心收尾与复现 | **未完成** | 已提供核心验收索引/复现记录；但 S0–S7 并非全通过：S1-AC-02/04 与 S4-AC-05 人工项未完成、S7-AC-02/04/05 部分、D-1 降级状态缺陷开放；存在未关闭硬门 |

**阶段结论：S7 未完整通过，停在 S7 登记阻塞，不进入 S8。**

- 阻塞项（按用户“S7完整完成后自动进入S8”自动推进的前提未满足）：
  1. S7-AC-05 外部分支保护：需仓库管理员配置并留证（或明确授权远端操作）；
  2. S7-AC-02 Grafana UI 查询证据与 D-2 降级指标排查；
  3. S7-AC-04 Qdrant 实测条件（需可用隔离 Qdrant 与明确资源/时间授权）；
  4. D-1 降级响应状态误标为 ANSWERED（需独立 S4 修复批次并重验受影响验收）；
  5. 历史人工项：S1-AC-02/04 逐题人工复核（7/179）、S4-AC-05 人工抽检（用户本人）。
- 以上任何一项未满足均不得把 S7 标为完成或启动 S8；S8 另行授权/满足前置后再评估（AGENTS 亦规定完成 S0–S7 不自动授权 S8，本次用户口头授权以 S7 完整通过为条件）。

## 6. 回归、跳过解释与产物

- 全量回归（默认跳过 LIVE/load/fault 条件测试，不记通过）：**470 项，0 失败，0 错误，17 跳过**，见 [full-suite.txt](full-suite.txt) 与 [skipped-tests.txt](skipped-tests.txt)。
- 跳过清单解释（17 项，全部为已说明的条件/opt-in 项，不计为通过）：
  - `S6DegradeQualityLiveTest`（1）：需 `-Ds6.live=true` 与 LIVE 预算（已在 S6-D 实跑）；
  - `S7BLoadTest`（1）、`S7BLiveSampleTest`（1）、`S7CFaultMetricsTest`（1）：需显式开关（均已在 S7-B/C 实跑并留证）；
  - `SemanticCacheQdrantTest`（7）：需真实 Qdrant 的 LIVE-only；
  - `S3HoldoutFinalTest`（1）：opt-in 保留集评测；
  - `ProviderUsageProbeTest`（3）、`ToolTraceProbeTest`（2）：opt-in 外部探针。
- 产物：`mutants/{permission,version,cache,quality}-mutant.txt`、`ci-gate-pass.txt`、`fault-and-dashboard-queries.json`、`full-suite.txt`、`skipped-tests.txt`、`core-acceptance-index.md`；S7-B 证据补充见 `../s7-b/report.md` §8。
- 现场：分支 `v1-s1-corpus-eval`，base `5e27834`；S7-C 无新增 LIVE 费用（累计新增预算 0.749659 元，余额约 4.25 元）；未 push/merge/tag/deploy；未连接在用库/卷；隔离 worktree 已移除。
- 状态：READY_TO_COMMIT（S7-C 批次收尾，S7 阶段阻塞，不进入 S8）。
