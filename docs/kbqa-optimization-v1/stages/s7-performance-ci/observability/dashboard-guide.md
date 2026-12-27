# S7 指标抓取与看板查询指南

对应 [S7 spec](../spec.md) S7-AC-02。本指南给出 Prometheus 抓取前提、指标语义、Grafana 面板查询与故障演示步骤。S7-A 已实跑 `/actuator/prometheus` 抓取（见 [evidence/s7-a/prometheus-metrics.txt](../../../evidence/s7-a/prometheus-metrics.txt)）；S7-C 已用真实 Prometheus 2.55.1 抓取应用并**通过 Prometheus HTTP API 执行下表 13 条看板同款 PromQL**，并完成正常/主模型故障/全模型故障/恢复演示，原始结果见 [evidence/s7-c/fault-and-dashboard-queries.json](../../../evidence/s7-c/fault-and-dashboard-queries.json)。**Grafana UI 未实际运行**（本机无 Grafana），因此不宣称 Grafana 面板截图证据；且故障演示发现两处开放项（见 §4 末尾），S7-AC-02 仍为部分。

## 1. 抓取前提（S7-A 实测修复）

1. `management.endpoints.web.exposure.include` 包含 `health,info,metrics,prometheus`。
2. **必须显式开启** `management.prometheus.metrics.export.enabled=true`：S7-A 在本机 Boot 3.4.4 上实测未开启时只装配 `SimpleMeterRegistry`，`/actuator/prometheus` 返回 404；显式开启后装配 `PrometheusMeterRegistry` 并暴露端点。主配置已加入 `PROMETHEUS_METRICS_EXPORT_ENABLED`（默认 true）。
3. 安全约束（沿用 `SecurityConfig`）：`/actuator/health` 公开；`/actuator/**` 需要 `ADMIN` 角色。Prometheus 抓取需在受控内网使用管理员 Bearer Token（不要把 Token 写入仓库/看板/查询参数；建议由秘密管理器注入 `authorization.credentials_file`）。匿名抓取应返回 401，普通用户 403。
4. 指标基数：自定义指标只带有限枚举标签（见 [trace-schema](trace-schema.md) §3）；如新增标签，必须保持枚举有限，禁止用户/空间/问题原文。

Prometheus 抓取配置示例（占位符不要填真实值）：

```yaml
scrape_configs:
  - job_name: kbqa-platform
    metrics_path: /actuator/prometheus
    authorization:
      type: Bearer
      credentials_file: /etc/prometheus/kbqa-admin.jwt
    static_configs:
      - targets: ['kbqa-internal:8080']
```

## 2. 面板与 PromQL

| 面板 | PromQL（示例） | 说明 |
|---|---|---|
| 问答请求速率 | `sum(rate(kbqa_request_total[5m]))` | 只统计进入 `KbQaService` 的请求 |
| 问答状态分布 | `sum by (status, reason) (increase(kbqa_request_total[15m]))` | `ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR`；`ERROR+GENERATION_FAILED` 视作生成失败 |
| 生成失败率 | `sum(rate(kbqa_request_total{status="ERROR"}[5m])) / clamp_min(sum(rate(kbqa_request_total[5m])), 1e-9)` | 分母包含失败请求 |
| 分阶段平均耗时 | `sum by (stage) (rate(kbqa_request_duration_seconds_sum[5m])) / clamp_min(sum by (stage) (rate(kbqa_request_duration_seconds_count[5m])), 1e-9)` | 阶段：rewrite/retrieval/prompt/llm/trust/citation/total |
| 分阶段最大耗时 | `max by (stage) (kbqa_request_duration_seconds_max)` | Timer 当前导出 count/sum/max；P50/P95/P99 以 S7-B 原始样本 nearest-rank 重算为准（见 load-test-plan） |
| 模型调用与错误 | `sum by (model, outcome) (rate(llm_call_total[5m]))` | outcome：SUCCESS/ERROR/DEGRADED（流式另有 CANCELLED） |
| 模型耗时 | `sum by (model) (rate(llm_call_duration_seconds_sum[5m])) / clamp_min(sum by (model) (rate(llm_call_duration_seconds_count[5m])), 1e-9)` | 网关计时包含重试/等待（按实际实现） |
| Token 速率 | `sum by (type) (rate(llm_token_total[5m]))` | prompt/completion |
| 成本速率（元/小时） | `sum(rate(llm_cost_micros_total[5m])) * 3600 / 1000000` | 单位：CNY 元；微元口径见 D-07 |
| 备用降级次数 | `sum(increase(llm_fallback_total[15m])) by (from_model)` | 仅记录降级成功的 from_model |
| 语义缓存 | `sum by (result) (increase(semantic_cache_total[15m]))` | result=hit/miss/error/skipped_sensitive；**注意**：当前 KB_QA prompt 含“不得”会命中 NEGATION 敏感条件，实测为 `skipped_sensitive`，且缓存默认关闭（D-07），不可用该面板宣称缓存收益 |
| 索引任务 | `sum by (status) (increase(kb_index_job_total[15m]))` | created/succeeded/failed/retry |
| HTTP 入口 | `sum by (uri, status) (rate(http_server_requests_seconds_count{uri="/api/kb/spaces/{spaceId}/ask"}[5m]))` | Boot 自动指标，uri 为路由模板 |
| HTTP 平均耗时 | `sum by (uri) (rate(http_server_requests_seconds_sum{uri="/api/kb/spaces/{spaceId}/ask"}[5m])) / clamp_min(sum by (uri) (rate(http_server_requests_seconds_count{uri="/api/kb/spaces/{spaceId}/ask"}[5m])), 1e-9)` | 端到端（含安全过滤/DB/模型） |
| JVM/进程 | `jvm_memory_used_bytes{area="heap"}`、`process_cpu_usage`、`jvm_threads_live_threads` | 资源观察，不作业务标签 |

建议看板分区：请求/错误 → 分阶段耗时 → 模型（token/成本/降级）→ 检索/索引 → HTTP/JVM。

## 3. Trace 与指标关联

- 指标发现异常（例如 `kbqa_request_total{status="ERROR",reason="GENERATION_FAILED"}` 上升）后，按时间窗检索 `com.kbqa.observability.qa` 日志的 `event=qa_trace`；用同 `requestId` 找 `http_request` 访问日志、用量记录 `trace_id`（前缀 `<requestId>:llm-`）和审计记录 `requestId`。
- 日志只含脱敏 `m-*` 标识与候选 chunk/version ID；需要核对原文时通过授权接口/DB 按 chunkId/versionId 查看，不在看板复制原文。
- 当前不支持从 Grafana exemplar 直接跳 trace（未接入 OTel/Tempo）；通过 requestId 时间窗检索日志完成定位。

## 4. 故障演示（S7-B/S7-C 执行并留证）

1. **模型不可用/降级**：将 stub 或上游指向失败端点，预期 `llm_call_total{outcome="ERROR"}` 上升、可重试错误触发 `llm_fallback_total` 或 `DEGRADED`；`kbqa_request_total{status="ERROR"}` 与响应话术一致。
2. **索引失败**：使向量写入失败，预期 `kb_index_job_total{status="failed"}` 增长且旧活动版本保持可检索。
3. **缓存敏感跳过**：可缓存问题与含否定/金额问题对比，预期前者按当前 prompt 行为记录 `skipped_sensitive`（若未来修复 `usableCache` 则重测并更新本指南）。
4. **观测失联**：关闭/阻断 exporter 或注入指标失败，业务仍返回，不泄露堆栈/凭据。

S7-C 实测结果与开放项（原始查询见 [fault-and-dashboard-queries.json](../../../evidence/s7-c/fault-and-dashboard-queries.json)）：

- 实测已覆盖：主模型故障触发 `llm_fallback_total`（≈1.075）与 `llm_call_total{outcome="ERROR"}` 上升、备用模型成功；全模型故障返回安全降级话术（无堆栈/凭据）；恢复后成功计数恢复。索引/缓存/失联场景见 S7-A/B/C 既有证据。
- **D-1**：全模型故障时 `kbqa_request_total` 记为 `ANSWERED` 而非 `ERROR/GENERATION_FAILED`，与“生成失败率/状态分布”面板语义冲突；需独立 S4 批次修复后重测。
- **D-2**：全模型故障返回降级话术时，查询时刻 `llm_call_total{model="none",outcome="DEGRADED"}` 为 0（`ERROR` 序列有值）；降级面板暂不可单独作为降级发生依据，待排查。
- 语义缓存：当前关闭且 KB_QA prompt 含“不得”命中 `skipped_sensitive`，面板无 hit/miss 序列属预期；不得据此宣称缓存收益。
- 故障演示的原始 Prometheus 快照与 13 条查询结果已保存在 S7-C 证据；Grafana UI 面板未运行，后续补 Grafana 截图前不勾选 AC-02 全通过。
