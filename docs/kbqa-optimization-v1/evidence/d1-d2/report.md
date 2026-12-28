# D-1/D-2 修复与排查报告（2026-12-28）

授权原文：“完成修复 D-1（S4 降级回复状态误标为 ANSWERED），排查 D-2（`llm_call_total{outcome="DEGRADED"}` 计数为 0）”。

范围：只处理网关降级响应在 `KbQaService` 的机器可判状态映射，以及降级指标的面板口径排查；不改网关候选/重试/配额策略、不改 S4 其它判定规则、不引入 LIVE 调用。现场：分支 `v1-s1-corpus-eval`，base/HEAD `b8256eefb082dc0f5f9176f1a59f3a5826347833`（CP-071）；复验期间无外部付费调用。

## 1. D-1：降级回复被误标 ANSWERED（已修复）

### 1.1 根因

`ModelGatewayImpl.call` 在主备候选全部失败（或配额拒绝）时**不抛异常**，而是返回 `GatewayResponse.routeType="DEGRADED"` 的兜底话术（[ModelGatewayImpl.java](../../../../src/main/java/com/kbqa/gateway/ModelGatewayImpl.java)）。`KbQaService` 原先只看“是否抛异常”决定 `generationFailed`，于是降级话术被当成正常答案送入 `AnswerTrustEvaluator`：话术中没有数字/条件类事实点，claim 提取为空 → 直接返回 `ANSWERED`，与 S4-AC-03“不把模型失败包装成无资料或正常答案”、S4-AC-06“无有效支持结论不作为 ANSWERED 显示”冲突。

S7-C 证据复现：`fault-all-1` 返回“当前模型服务繁忙，请稍后重试。”，`qaStatus=ANSWERED`（[../s7-c/fault-and-dashboard-queries.json](../s7-c/fault-and-dashboard-queries.json)）。

### 1.2 修复

[KbQaService.java](../../../../src/main/java/com/kbqa/kb/KbQaService.java)：

1. 网关返回 `routeType=DEGRADED` 时置 `generationFailed=true`，状态机落 `ERROR/GENERATION_FAILED`；
2. 该路径保留网关的安全话术原文（“当前模型服务繁忙，请稍后重试。”/“今日调用配额已用尽…”），不再被笼统的“回答生成失败”覆盖，用户仍能区分繁忙与配额用尽；
3. 多轮上下文过滤补一条：`answerStatus=ERROR` 的助手消息（含降级话术）不进入后续 Prompt 历史，避免模型把兜底话术当成上一轮答案（原先只按“回答生成失败”前缀过滤，覆盖不到降级话术）。

### 1.3 复验

- 单元/端到端：`KbQaServiceTest`（21 项，新增 `degradedGatewayAnswerIsGenerationFailureNotAnswered`）、`S4EndToEndFaultTest`（5 项，新增 `gatewayDegradedAnswerIsExplicitErrorAndExcludedFromHistory`），均 0 失败 0 跳过。
- 真实 HTTP + stub 全模型故障（`S7CFaultMetricsTest`，Prometheus 2.55.1 抓取真实 `/actuator/prometheus`）：

| 阶段 | 输入/故障 | HTTP | QA 状态 | 答案前缀 |
|---|---|---|---|---|
| ok | 正常 | 200 | CLARIFY / MISSING_CONDITION | 根据资料，禁止上传机密数据到公共网盘 [1]。 |
| primary-fail | 主模型 500，降级到备用 | 200 | CLARIFY / MISSING_CONDITION | 根据资料，禁止上传机密数据到公共网盘 [1]。 |
| all-fail | 主备模型均 500 | 200 | **ERROR / GENERATION_FAILED** | 当前模型服务繁忙，请稍后重试。 |
| recover | 恢复 | 200 | CLARIFY / MISSING_CONDITION | 根据资料，禁止上传机密数据到公共网盘 [1]。 |

修复前同一用例为 `ANSWERED`（S7-C 证据）；修复后 `kbqa_request_total{status="ERROR",reason="GENERATION_FAILED"}` 计数为 1（累计），生成失败率/状态分布面板语义恢复一致。

## 2. D-2：`llm_call_total{outcome="DEGRADED"}` 读数为 0（已结案，非指标缺失）

### 2.1 结论

降级计数**已经正确上报**，读数为 0 是 PromQL `increase()` 的口径问题：Micrometer 计数器在第一次 `increment` 时才创建时间序列，序列的首个采样点已经包含那次增量；此后若无新增量，`increase()` 认定的“窗口内增量”就是 0。

### 2.2 证据（同一次运行、同一 5m 窗口）

原始查询见 [fault-and-dashboard-queries.json](fault-and-dashboard-queries.json)（本目录，D-1 修复后重跑）：

| 序列 | `sum by (model,outcome)(llm_call_total)` 累计 | `sum by (model,outcome)(increase(llm_call_total[5m]))` | 实际事件 |
|---|---|---|---|
| `deepseek-v4-pro` / SUCCESS | 2 | 1.12 | 正常 + 恢复 |
| `deepseek-v4-pro` / ERROR | 2 | 1.15 | 主模型故障 + 全模型故障 |
| `deepseek-v4-flash` / SUCCESS | 1 | 0 | 主模型故障时备用成功（一次性） |
| `deepseek-v4-flash` / ERROR | 1 | 0 | 全模型故障时备用失败（一次性） |
| `none` / DEGRADED | 1 | 0 | 全模型故障返回降级话术（一次性） |

累计计数与 4 次问答的实际调用次数完全吻合（pro 2 次成功、2 次失败；flash 1 次成功、1 次失败；降级 1 次）。同一现象在 `kbqa_request_total{status="ERROR",reason="GENERATION_FAILED"}` 上也复现：累计 1、`increase` 0。

### 2.3 佐证测试

`ModelGatewayImplTest.degradedOutcomeCounterIsEmittedForDashboard` 直接对 `SimpleMeterRegistry` 断言：全候选失败后 `llm_call_total{model="none",scene="KB_QA",outcome="DEGRADED"}` 计数为 1，保证“降级发生 → 计数 +1”不被回归破坏。

### 2.4 处置

- 代码不需要改指标上报；`S7CFaultMetricsTest` 增加累计计数面板 `sum by (model,outcome)(llm_call_total)` 并断言 `model="none",outcome="DEGRADED"` ≥ 1，使故障演示不再依赖 `increase()`。
- [dashboard-guide.md](../../stages/s7-performance-ci/observability/dashboard-guide.md) 增加 §2.1 说明：判断“是否发生过”看累计计数，判断速率/趋势才用 `rate`/`increase`，一次性故障演示需先把窗口起点放到序列创建之后仍有采样点的位置。

## 3. 复现命令

```powershell
# D-1/D-2 单元与端到端
.\mvnw.cmd -B "-Dtest=KbQaServiceTest,S4EndToEndFaultTest,ModelGatewayImplTest" test

# 真实 Prometheus 故障演示 + 看板 PromQL（需 target/tools/prometheus 二进制，零外部付费）
.\mvnw.cmd -B "-Dtest=S7CFaultMetricsTest" "-Ds7.fault=true" "-Ds7.c.out=docs/kbqa-optimization-v1/evidence/d1-d2" test

# 全量回归
.\mvnw.cmd -B test
```

## 4. 已测差异与限制

- 已测源码/测试差异（`git diff -- src/main/java src/test/java`）sha256：`EA3633A7F4975BB344B1D1E7DDC31AF5EB81ED4E46AE23745C5218E240DDE8A3`。
- 全量回归：**75 套 / 473 项 / 失败 0 / 错误 0 / 跳过 17**（S7-C 基线 470 项，新增本批 3 项），CI 必选门禁 `RESULT=PASS`；明细与跳过项见 [full-suite.txt](full-suite.txt)。
- 本轮无 LIVE 模型调用、无新增费用；故障演示使用本地 stub + 本机 Prometheus 2.55.1。
- 未改动：网关候选/降级/配额/重试策略、S4 其它判定规则（claim 支持性、冲突、超范围）、前端展示。
- 仍开放（与本批无关）：S7-AC-02 缺 Grafana UI 运行证据、S7-AC-04 Qdrant 条件未测、S7-AC-05 外部分支保护未配置、S1-AC-02/04 与 S4-AC-05 人工项待用户本人。
