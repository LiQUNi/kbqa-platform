# S7-A Trace 与日志字段协议

对应 [S7 spec](../spec.md) S7-AC-01。本协议描述当前实现，不宣称已接入 OpenTelemetry/Span 导出器；当前通过「结构化日志 + MDC requestId + Micrometer 指标」实现可关联、可脱敏的请求轨迹。

## 1. 关联键

| 项 | 规则 |
|---|---|
| HTTP 头 | 接受 `X-Request-Id`（`^[A-Za-z0-9._:-]{1,64}$`，最长 64）；非法/缺失由 `RequestTraceFilter` 生成 `req-<uuid>`；响应头回写最终 requestId |
| MDC | 过滤链进入时写 `MDC["traceId"]=requestId`，`finally` 清理；直接调用 `KbQaService.ask` 时若 MDC 无值则临时绑定并在方法结束恢复 |
| 响应字段 | `POST /api/kb/spaces/{spaceId}/ask` 响应新增 `requestId`、`queryId`（`q-<uuid>`），向后兼容 |
| 用量记录 | `ModelGatewayImpl` 生成 `traceId`：有请求上下文时为 `<requestId>:llm-<8hex>`，否则仍为 UUID；同请求的多次模型调用共享 requestId 前缀但独立 traceId；流式配额键额外带 `:stream` |
| 审计 | `SecurityAuditService` 复用 `MDC["traceId"]` 作为 `requestId`，与请求 trace 对齐 |

## 2. 日志通道与字段

| Logger | 触发 | 字段（JSON 单行） |
|---|---|---|
| `com.kbqa.observability.http` | 每个 HTTP 请求结束 | `event=http_request`, `requestId`, `method`, `route`（Spring MVC 路由模板，未匹配为 `unmatched`）, `status`, `durationMs`, `errorClass`（异常简单类名，不含消息） |
| `com.kbqa.observability.qa` | 每次 `KbQaService.ask` 结束（含无证据提前返回） | 见下表 |

`qa_trace` 字段：

| 字段 | 含义 | 隐私/基数约束 |
|---|---|---|
| `requestId` / `queryId` / `messageId` | 请求关联、单次查询、助手消息 | 随机 UUID，不含用户输入 |
| `userMasked` / `spaceMasked` / `conversationMasked` | `m-` + SHA-256 前 12 位十六进制（稳定不可逆） | 不落原始 ID |
| `status` / `reason` | `AnswerStatus` 与 reason 码 | 有限枚举 |
| `rewrite.applied/version` | 是否改写与规则版本 | 有限枚举 |
| `retrieval.mode/rerank/chunking` | 检索策略快照 | 有限枚举 |
| `retrieval.candidates[]` | `chunkId`、`versionId`、`documentId`、`validation`（VALID/INVALID/UNVERIFIED）、`failureCode` | 仅 ID 与枚举，不含 chunk/答案原文 |
| `prompt.key/version` | 实际使用的 Prompt key 与版本 | 有限枚举/整数 |
| `model.id/routeType/cacheHit/usageSource/promptTokens/completionTokens/costMicros` | 实际模型、路由（PRIMARY/FALLBACK/CACHE/DEGRADED/none）、缓存状态、token/成本 | 不含客户端 Key、单价敏感值 |
| `stagesMs.{rewrite,retrieval,prompt,llm,trust,citation,total}` | 各阶段毫秒耗时（0 表示该阶段未发生或 <1ms） | 数值 |
| `citations.{total,valid,invalid,unverified}`、`claims.{total,supported}` | 引用校验与 claim 汇总 | 数值 |

## 3. 指标（有限枚举标签）

| 指标 | 类型 | 标签 | 来源 |
|---|---|---|---|
| `kbqa_request_total` | Counter | `status`（ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR/UNKNOWN）、`reason`（reason 码或 NONE） | `QaTraceRecorder` |
| `kbqa_request_duration` | Timer | `stage`（rewrite/retrieval/prompt/llm/trust/citation/total） | `QaTraceRecorder` |
| `kbqa_citation_total` | Counter | `validation`（valid/invalid/unverified） | `QaTraceRecorder` |
| `kbqa_claim_total` | Counter | `support`（supported/other） | `QaTraceRecorder` |
| `llm_call_total` | Counter | `model`、`scene`、`outcome`（SUCCESS/ERROR/DEGRADED…） | 网关既有实现 |
| `llm_call_duration` | Timer | `model`、`scene` | 网关既有实现 |
| `llm_token_total` | Counter | `model`、`type`（prompt/completion） | 网关既有实现 |
| `llm_cost_micros_total` | Counter | `model`、`scene`（CNY 微元） | 网关既有实现 |
| `llm_fallback_total` | Counter | `from_model` | 网关既有实现 |
| `semantic_cache_total` | Counter | `result`（hit/miss/error/skipped_sensitive） | S7-A 新增 |
| `kb_index_job_total` | Counter | `status`（created/succeeded/failed/retry） | S7-A 新增 |
| `http_server_requests` / `jvm_*` / `process_*` | Boot 自动 | 框架默认（`uri` 为路由模板） | Actuator/Micrometer |

禁止把 `userId`、`spaceId`、`conversationId`、`question`、`answer`、邮箱、IP 作为任何指标标签；所有自定义标签为有限枚举。

## 4. 失败隔离与限制

- 观测写日志/指标异常被捕获吞掉，不影响 `ask` 返回；`RequestTraceFilter` 的 MDC/响应头写入失败也不阻断过滤链。
- 当前不包含真实 OpenTelemetry Span 导出；阶段耗时由服务内 `System.nanoTime` 测量，跨线程流式调用只有网关指标与用量记录。
- 网关 `usableCache` 当前对 KB_QA 使用拼接后的 `userPrompt`（含资料边界“不得…”），按 D-07 敏感条件会记录 `skipped_sensitive`，因此 KB_QA 的 `semantic_cache_total{result="hit|miss"}` 在该路径不会增长；这是本轮实测发现（保留现状，缓存默认关闭，见 S7-A 报告）。
- 原始 span 采样与日志落盘策略（滚动/脱敏存储）不在本批范围；日志由部署侧收集。

## 5. 样例

实际测试产出见 [evidence/s7-a/qa-trace-one-line.json](../../../evidence/s7-a/qa-trace-one-line.json)、[trace-sample.jsonl](../../../evidence/s7-a/trace-sample.jsonl)、[http-access-log.jsonl](../../../evidence/s7-a/http-access-log.jsonl)。
