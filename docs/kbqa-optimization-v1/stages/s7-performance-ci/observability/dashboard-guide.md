# S7 指标抓取与看板查询指南

对应 [S7 spec](../spec.md) S7-AC-02。本指南给出 Prometheus 抓取前提、指标语义、Grafana 面板查询与故障演示步骤。S7-A 已实跑 `/actuator/prometheus` 抓取（见 [evidence/s7-a/prometheus-metrics.txt](../../../evidence/s7-a/prometheus-metrics.txt)）；S7-C 已用真实 Prometheus 2.55.1 抓取应用并**通过 Prometheus HTTP API 执行下表 13 条看板同款 PromQL**，并完成正常/主模型故障/全模型故障/恢复演示，原始结果见 [evidence/s7-c/fault-and-dashboard-queries.json](../../../evidence/s7-c/fault-and-dashboard-queries.json)。**Grafana UI 未实际运行**（本机无 Grafana），因此不宣称 Grafana 面板截图证据；故障演示发现的两处缺陷（D-1 降级状态误标、D-2 降级计数口径疑点）已在独立批次修复/结案并复验（见 §4 与 [evidence/d1-d2/report.md](../../../evidence/d1-d2/report.md)），S7-AC-02 仅因缺少 Grafana UI 证据仍为部分。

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
| 问答状态分布 | `sum by (status, reason) (increase(kbqa_request_total[15m]))`，配合 `sum by (status, reason) (kbqa_request_total)` | `ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR`；`ERROR+GENERATION_FAILED` 视作生成失败（含网关降级话术，D-1 已修复） |
| 生成失败率 | `sum(rate(kbqa_request_total{status="ERROR"}[5m])) / clamp_min(sum(rate(kbqa_request_total[5m])), 1e-9)` | 分母包含失败请求 |
| 分阶段平均耗时 | `sum by (stage) (rate(kbqa_request_duration_seconds_sum[5m])) / clamp_min(sum by (stage) (rate(kbqa_request_duration_seconds_count[5m])), 1e-9)` | 阶段：rewrite/retrieval/prompt/llm/trust/citation/total |
| 分阶段最大耗时 | `max by (stage) (kbqa_request_duration_seconds_max)` | Timer 当前导出 count/sum/max；P50/P95/P99 以 S7-B 原始样本 nearest-rank 重算为准（见 load-test-plan） |
| 模型调用与错误 | `sum by (model, outcome) (rate(llm_call_total[5m]))` | outcome：SUCCESS/ERROR/DEGRADED（流式另有 CANCELLED） |
| 模型调用累计（降级判定） | `sum by (model, outcome) (llm_call_total)` | “是否发生过降级/失败”以累计计数为准，见 §2.1 的 `increase()` 口径限制 |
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

### 2.1 `increase()` 与新建序列的口径限制（D-2 结论）

`increase()`/`rate()` 只能看到查询窗口内**相邻采样点之间的增量**。若某条计数器序列是窗口内首次创建（Micrometer 在第一次 `increment` 时才注册计数器），首个采样点已经带着这次增量，后续采样值不变，`increase()` 会算出 0。实测（S7-C 与 D-1/D-2 复验同窗口数据）：

| 序列 | 累计计数 `llm_call_total` | `increase(llm_call_total[5m])` | 说明 |
|---|---|---|---|
| `{model="deepseek-v4-flash",outcome="SUCCESS"}` | 1 | 0 | 主模型故障时的备用成功，一次性事件 |
| `{model="deepseek-v4-flash",outcome="ERROR"}` | 1 | 0 | 全模型故障时备用失败 |
| `{model="none",outcome="DEGRADED"}` | 1 | 0 | 全模型故障触发的降级（D-2 原疑点） |

原始数据见 [evidence/d1-d2/fault-and-dashboard-queries.json](../../../evidence/d1-d2/fault-and-dashboard-queries.json)。因此：

- **判断“是否发生过”**（降级/失败/缓存敏感跳过）用累计计数 `llm_call_total`、`llm_fallback_total`、`kbqa_request_total`；这些计数器只在进程重启时归零。
- **判断“速率/趋势”**用 `rate()`/`increase()`，前提是该序列在窗口开始前就已存在（长期运行实例满足）。
- 故障演示类一次性事件若必须用 `increase()`，请把窗口起点设在进程启动之后且事件之前仍有采样点，或多发几次同类事件后再断言。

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
- **D-1（已修复并复验）**：全模型故障/配额拒绝时网关不抛异常而是返回兜底话术，业务侧原先把它当正常答案，`kbqa_request_total` 记为 `ANSWERED`。修复：`KbQaService` 见 `routeType=DEGRADED` 即按生成失败处理，落 `ERROR/GENERATION_FAILED`（保留网关的安全话术原文），并把 ERROR 状态的历史消息排除出多轮上下文。复验：`fault-all-1` 返回 `ERROR/GENERATION_FAILED` + “当前模型服务繁忙，请稍后重试。”，见 [evidence/d1-d2/report.md](../../../evidence/d1-d2/report.md)。
- **D-2（已排查结案）**：不是指标未上报。同一次复验中 `llm_call_total{model="none",outcome="DEGRADED"}` 累计计数为 1，而 `increase()` 为 0；原因见 §2.1（窗口内新建序列的首个增量被首个采样点吞掉）。降级判定请看累计计数面板，不要用 `increase()` 为 0 推断“没有降级”。
- 语义缓存：当前关闭且 KB_QA prompt 含“不得”命中 `skipped_sensitive`，面板无 hit/miss 序列属预期；不得据此宣称缓存收益。
- 故障演示的原始 Prometheus 快照与查询结果已保存在 S7-C 证据（14 条，含 `llm_call_total` 累计快照）；D-1/D-2 复验证据在 [evidence/d1-d2](../../../evidence/d1-d2/report.md)。

### 4.1 Grafana 实跑（S7-D 已补齐，AC-02 据此判通过）

S7-C 时只用 Prometheus HTTP API 执行同款 PromQL；S7-D 补上了真实 Grafana 实例与看板证据：

1. 隔离 Grafana（11.3.0 容器，`127.0.0.1` 唯一端口、临时卷、本批删除）→ 建 Prometheus 数据源（proxy，URL 用容器视角 `http://host.docker.internal:<port>`）→ 数据源健康检查 `status: OK`。
2. 用本文件 §2 的同一组 PromQL 建看板（16 面板），再用 **Grafana `/api/ds/query`** 逐面板查询，返回帧原样落盘；`error_ratio`/`llm_fallback_total`/`semantic_cache_total` 为空属预期（无 ERROR、无降级、缓存关闭）。
3. 看板截图 + 看板 JSON + 查询帧：`evidence/s7-d/grafana/{dashboard.png,dashboard.json,queries.json}`，实测数值与限定见 [evidence/s7-d/report.md](../../../evidence/s7-d/report.md)。

复现（需本机 Docker 与 `target/tools/prometheus`）：

```powershell
docker run -d --name kbqa-s7d-grafana-3c81b2 -p 127.0.0.1:13917:3000 -e GF_SECURITY_ADMIN_PASSWORD=<随机口令> `
  -e GF_AUTH_ANONYMOUS_ENABLED=true -e GF_AUTH_ANONYMOUS_ORG_ROLE=Viewer docker.m.daocloud.io/grafana/grafana:11.3.0
.\mvnw.cmd -B test -Dtest=S7DGrafanaDashboardTest "-Ds7d.grafana=true" `
  "-Ds7d.grafana.base-url=http://127.0.0.1:13917" "-Ds7d.grafana.password=<同一口令>"
```

> 说明：截图来自 headless 浏览器打开看板 URL，不是 Grafana 自身 `grafana-image-renderer` 出图；告警规则仍未配置。
