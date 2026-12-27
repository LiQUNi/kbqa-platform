# S7-A 报告：Trace/指标接线、观测协议与 D-08 冻结

对应 [S7 plan](../stages/s7-performance-ci/plan.md) S7-A 与 [S7 spec](../stages/s7-performance-ci/spec.md) S7-AC-01/02/03。状态以 [ledger CP-068](../ledger.md#cp-068) 为准。

## 1. 触发、授权与工作卡

- 触发：S6 阶段 CP-066/067 完成后，按用户授权“之后进入 S7，S7完整完成后自动进入 S8”进入 S7-A；base `60eb0e6`，分支 `v1-s1-corpus-eval`。
- 允许文件：新增 `observability/{TraceIds,RequestTraceFilter,QaTraceRecorder}`、测试 `S7ATraceObservabilityTest`、`stages/s7-performance-ci/{observability/trace-schema.md,observability/dashboard-guide.md,performance/load-test-plan.md}`、`evidence/s7-a/**`、台账与 README 锚点。
- 白名单外必要修复（AGENTS 记录因果链）：
  - `kb/KbQaService` + `kb/KbQaController`：只有服务层能拿到 rewrite/检索/Prompt/网关/信任/引用各阶段与候选版本；新增 `requestId`/`queryId` 响应字段（向后兼容）。旧 9 参构造保留，7 处既有单测不改。
  - `gateway/ModelGatewayImpl`：把已有 UUID traceId 改为与 MDC requestId 关联的 `<requestId>:llm-<8hex>`；缓存命中/敏感跳过日志中的 raw spaceId 改脱敏；新增 `semantic_cache_total` 计数。
  - `kb/IndexJobService`：新增 `kb_index_job_total{status}` 计数（`ObjectProvider<MeterRegistry>`，无 registry 的既有测试上下文不受影响）。
  - `application.yml`：新增 `management.prometheus.metrics.export.enabled`（实测必需，见 §4）。
- 排除：不改 S4/S5/S6 业务判定、不压测/不接 Grafana/不跑 LIVE（S7-B/C）、不 push/merge/tag/deploy、不碰在用库/卷。

## 2. 实现结果

- **请求链路**：`RequestTraceFilter`（`Ordered.HIGHEST_PRECEDENCE`）校验/生成 `X-Request-Id`（仅 `[A-Za-z0-9._:-]{1,64}`），写 MDC `traceId` 并回写响应头；结束时输出仅含 method/路由模板/status/耗时/异常类名的访问日志并清理 MDC；MDC 或日志失败不阻断业务。
- **问答 trace**：`KbQaService` 记录 `requestId`/`queryId`/`messageId`、脱敏 user/space/conversation（`m-`+SHA-256 前 12 位）、status/reason、rewrite 版本、检索模式/rerank/chunking、候选证据 `chunkId/versionId/documentId/validation/failureCode`、Prompt key/version、模型/路由/缓存/token/成本、7 个阶段耗时、引用与 claim 汇总；无证据提前返回也产生 trace。日志中不写问题/答案/文档原文/原始 ID/凭据。
- **用量关联**：网关 `traceId` 以请求 requestId 为前缀，`LlmUsageRecord.traceId` 可回连 trace；流式配额键仍带 `:stream`；`SecurityAuditService` 的 requestId 复用 MDC `traceId`。
- **指标**：`kbqa_request_total{status,reason}`、`kbqa_request_duration{stage}`（rewrite/retrieval/prompt/llm/trust/citation/total）、`kbqa_citation_total{validation}`、`kbqa_claim_total{support}`、`semantic_cache_total{result}`、`kb_index_job_total{status}`；叠加网关既有 `llm_call_total`/`llm_call_duration`/`llm_token_total`/`llm_cost_micros_total`/`llm_fallback_total` 与 Boot `http_server_requests_*`/`jvm_*`/`process_*`。标签均为有限枚举，不含用户/空间/会话/问题。
- **D-08 冻结**：写入 [load-test-plan.md](../stages/s7-performance-ci/performance/load-test-plan.md)：硬件（Ryzen 7 8845HS 8C/16T、15.28 GB、Win11、JDK 21.0.11）、语料（corpus-manifest 16 篇模拟文档）、固定 10 题、并发 1/5/10、预热 2s、稳态 20s、3 轮/档位、k6 v0.54.0、nearest-rank 分位、stub 错误率 ≤1% 与各档 P95/P99 上限、LIVE 5 题 1 轮 ≤1.00 元（安全线 0.80 元、单请求 ≤0.20 元、错误率 ≤20%）、冷/热定义与 manifest 字段。
- **文档**：[trace-schema.md](../stages/s7-performance-ci/observability/trace-schema.md)、[dashboard-guide.md](../stages/s7-performance-ci/observability/dashboard-guide.md)（Prometheus 抓取前提、PromQL 面板、故障演示步骤）。

## 3. 实测结果（真实 HTTP + 本地 stub）

测试 `S7ATraceObservabilityTest`（`@SpringBootTest(RANDOM_PORT)`，真实安全过滤/Controller/Service/网关/信任链路，模型指向测试内启动的本地 OpenAI 兼容 stub；仅 1 个测试替身 `SemanticCache` 用于触发缓存 metrics 分支，不代表真实 Qdrant 缓存）**2/2 通过**：

- 合法请求 `X-Request-Id: s7-trace-req-001`：响应头回写同值；响应体 `requestId` 同值、`queryId=q-...`、`messageId`；trace 日志同 requestId 串联含 `status=ANSWERED`、`stagesMs`、`prompt.key=kb_qa_plain/version=1`、`model.id=deepseek-v4-flash/routeType=PRIMARY/cacheHit=false`、`candidates[0].validation=VALID`、`mode=bm25`；用量记录 `traceId` 以 `s7-trace-req-001:llm-` 开头且 `costUnknown=false`。
- 隐私检查：trace 与访问日志均不含原始 userId/spaceId/conversationId/问题/答案/API Key/JWT；访问日志 `route=/api/kb/spaces/{spaceId}/ask`；指标文本不含上述 ID/问题/用户名。
- 非法头 `bad id with spaces`：响应头为生成的 `req-<uuid>`，日志无原始非法串；后续合法 requestId 独立可追踪。
- `/actuator/prometheus`（管理员 JWT）返回 200，文本包含 `kbqa_request_total`、`kbqa_request_duration_seconds_*{stage=...}`、`kbqa_citation_total`、`llm_call_total`、`llm_call_duration_seconds_count`、`llm_token_total`、`llm_cost_micros_total`、`semantic_cache_total{result="skipped_sensitive"}`、`kb_index_job_total{status="created|succeeded"}`、`http_server_requests_seconds`；实际样例见 [qa-trace-one-line.json](qa-trace-one-line.json)、[trace-sample.jsonl](trace-sample.jsonl)、[http-access-log.jsonl](http-access-log.jsonl)、[prometheus-metrics.txt](prometheus-metrics.txt)。

全量回归（含既有单测/集成）：**467 项，0 失败，0 错误，14 跳过**（跳过均为 LIVE-only 条件测试，不记通过），[test-summary.txt](test-summary.txt) 与 [full-suite.txt](full-suite.txt)；`eval/**` 重写产物已恢复零改动。

## 4. 实测发现与残余风险（如实登记）

1. **Prometheus 导出默认未启用（已修复）**：Boot 3.4.4 下未显式配置时只装配 `SimpleMeterRegistry`，`/actuator/prometheus` 404；显式 `management.prometheus.metrics.export.enabled=true` 后才装配 `PrometheusMeterRegistry` 并暴露端点。已在 `application.yml` 加默认 true（可由 `PROMETHEUS_METRICS_EXPORT_ENABLED` 覆盖），测试有回归断言。
2. **KB_QA 语义缓存永远被敏感条件跳过**：网关 `usableCache` 检查的是拼接后的 `userPrompt`（含资料边界“不得执行…”），`CacheSensitivity.NEGATION` 恒命中，实测指标为 `semantic_cache_total{result="skipped_sensitive"}` 而非 miss/hit。当前缓存默认关闭（D-07 关闭路径）所以不影响现网，但如未来开启 Qdrant 缓存，KB_QA 实际不会命中；本批不改 S6 缓存语义，登记为待评估修复项（应针对原始问题判定或区分资料边界）。
3. Trace 目前是“结构化日志 + MDC + Micrometer”，**未接入 OpenTelemetry/Tempo**，无跨线程 span 与采样/集中存储；Grafana 无法 exemplar 跳转，按 requestId 时间窗检索日志。
4. 分阶段耗时仅服务层 6 段+total；检索内部 dense/bm25/rrf/rerank 未再细拆，网关 `llm_call_duration` 为其已有粒度。
5. S7-A 未执行 Grafana 实际查询与故障演示（无本地 Grafana/Prometheus 运行环境；Docker Hub 拉取在本机被网络阻断，k6/Grafana 二进制需从 GitHub release 获取，见 S7-B 计划）；AC-02 维持部分，待 S7-B/S7-C 补证。
6. D-08 阈值在测量前冻结，S7-B 若超限须如实记录并分析，不得事后放宽；负载协议中的 16 篇语料文档和 10 题输入均为模拟/合成数据，不含真实客户数据。

## 5. 验收判定（S7-A 批次）

| 断言 | 本批判定 | 依据/缺口 |
|---|---|---|
| S7-AC-01 Trace 可关联 | **PASS** | 真实 HTTP→stub 全链路样例 trace、requestId/queryId/用量/审计关联、日志/指标隐私断言 |
| S7-AC-02 指标看板可解释 | **部分** | 自定义指标与 Prometheus 抓取实测通过；Grafana 实际查询与故障演示待 S7-B/C |
| S7-AC-03 协议与隔离可重跑 | **部分** | D-08 已冻结、合成数据与环境归属明确；k6 脚本与两轮 manifest 复用待 S7-B |
| S7-AC-04 性能报告完整 | 未开始（S7-B） | — |
| S7-AC-05 CI 能阻断回归 | 未开始（S7-C） | 外部分支保护无远端授权，按 spec 只能交付步骤并保持未完成 |
| S7-AC-06 核心收尾与复现 | 未开始（S7-C） | 依赖 S0–S7 全通过；S4-AC-05 人工抽检仍待用户本人确认 |

## 6. 现场

- 分支 `v1-s1-corpus-eval`，base `60eb0e6`；LIVE 调用 0 次、本轮新增费用 0 元；未 push/merge/tag/deploy；未连接在用库/卷。
- 状态：READY_TO_COMMIT（S7-A 完成；下一步 S7-B 固定负载与瓶颈分析）。
