# S6-C 报告：配额、对账与质量成本闭环

对应 [S6 plan](../../stages/s6-model-governance/plan.md) S6-C；协议见 [model-gateway-policy.md](../../stages/s6-model-governance/design/model-gateway-policy.md) §8；状态见 [ledger CP-062](../../ledger.md#cp-062)。

## 1. 交付

| 文件 | 作用 |
|---|---|
| `gateway/entity/LlmQuotaReservation` + `repository/LlmQuotaReservationRepository` | 配额预占状态机（RESERVED → SETTLED / RELEASED），按用户/空间/日窗口查询 |
| `gateway/QuotaService` + `QuotaExceededException` | 预占（串行化检查）、按实际用量结算、失败释放、过期预占回收 |
| `gateway/entity/LlmUsageRecord` 增量 | `attempt_no`、`cost_unknown`、`currency`；唯一键 `(trace_id, attempt_no)` |
| `gateway/UsageRecorder` | 幂等落库：先查 `(trace_id, attempt_no)`，唯一键冲突按幂等忽略 |
| `gateway/PricingCalculator` | `priceOf(...).known` 与 `CostEstimate`：未知单价不再写 0 |
| `gateway/UsageReconciliationService` | 对账汇总：实际/估算/unknown、按 route/outcome/usage_source 分组 |
| `gateway/ModelGatewayImpl` | `attemptNo` 记账、成本 unknown 标记、配额预占/结算（call/callEntity/stream） |
| `S6CQuotaAndCostTest` | 9 项：预占/结算、并发限额、过期回收、配额拒绝、幂等、未知成本、对账、降级成本对比 |

## 2. 配额与计费（S6-AC-05）

| 场景 | 期望 | 实测 |
|---|---|---|
| 预占 100 → 结算 80 | 已用从 100 变 80，状态 SETTLED | 通过（`reservationIsCountedThenSettledWithActualTokens`） |
| 10 并发 × 50 / 上限 200 | 只允许 4 次成功、6 次拒绝，已用 ≤ 200 | **4 成功 / 6 拒绝**（`concurrentReservationsCannotExceedDailyLimit`） |
| 崩溃残留（过期 RESERVED） | 不计入已用；`releaseExpired` 置 RELEASED | 通过（`expiredReservationIsReleased`） |
| 配额超限请求 | 不打上游，返回明确话术，落 `QUOTA_REJECTED` | 上游调用 0 次；`QUOTA_EXCEEDED_ANSWER` + 1 条记录 |
| 同 `(trace,0)` 重复写入 | 只留 1 条 | 1 条 |
| 同 trace 的 `attempt=1` | 不能被幂等过滤 | 2 条（`usageRecordIsIdempotentByTraceAndAttempt`） |
| 未配置单价 | `cost_unknown=true`、币种 CNY、不写 0 | 通过（`unknownPriceIsFlaggedInsteadOfZero`） |
| 对账分组 | 已知成本不含 unknown；按 route/outcome/source 分开 | 通过（`reconciliationSeparatesRouteSourceAndUnknownCost`） |

口径说明：同步/结构化调用按**候选序号**记 `attempt_no`（主模型 0、备用 1 起）；同一候选内部的自动重试由韧性层完成，其成本已包含在该次上游返回的 usage 中（无独立可观测 token，不重复计）。流式按"主模型 0 / 备用 1"记，配额按估算 token 结算。

## 3. 降级成本对比（S6-AC-06 的部分证据）

固定 10 条输入 + 本地 stub（主模型每次 429，备用模型每次返回固定答案）：

```text
[S6C-REPORT] fallback success=10/10, primary errors=10, p95=8ms, tokens=120, costMicrosKnown=160, unknown=0
```

（同一用例单独运行时 p95 为 49 ms，全量运行时为 8 ms——stub 无网络耗时，只说明分位计算可用，不代表线上延迟。）

| 指标 | 主模型 | 备用模型 |
|---|---|---|
| 成功次数 | 0/10（全部 429） | 10/10 |
| 失败尝试 | 10（每次请求 1 次） | 0 |
| 平均每请求 token | 0（失败无 usage） | 12（prompt 8 + completion 4） |
| 成本 | 0 微元 | 160 微元（10 × 16） |
| P95 端到端延迟 | — | 8 ms（全量运行时；stub 无网络耗时） |

**边界**：这只是"降级后仍可用、成本可算、延迟可测"的机制证据，stub 答案**不代表真实模型质量**；`降级质量/引用` 未在本轮可复现数据集上重测，沿用 S4 的引用校验结论（降级答案同样经过 S4/S5 链路，未绕过）。

## 4. 全量回归

```powershell
.\mvnw.cmd -B test
# Tests run: 456, Failures: 0, Errors: 0, Skipped: 13
```

13 项跳过均为 LIVE-only（Qdrant 语义缓存等），按"跳过不记通过"处理；Surefire 汇总见 [full-suite.txt](full-suite.txt)；`docs/.../eval/**` 被测试重写的产物已恢复。首轮全量曾出现 `WeatherFunctionCallingTest` 空指针（测试用 `null` 表示"无配额 Bean"），已修复为可空可选依赖并复跑通过——该失败保留在此说明，不掩盖。

## 5. 阶段复核（S6-AC-01 ~ 06）

| 断言 | 判定 | 依据 |
|---|---|---|
| S6-AC-01 错误与重试有界 | PASS | S6-B §2/§3：分类、attempt 轨迹、总 deadline、流式空闲/取消 |
| S6-AC-02 熔断降级可恢复 | PASS | S6-B §4：半开限量 ≤2、流中断不重放、全失败明确错误 |
| S6-AC-03 Prompt 版本与缓存一致 | PASS | S6-B §5：发布校验、回滚保历史、版本随请求/usage/缓存 |
| S6-AC-04 语义缓存校准 | PASS（关闭路径） | S6-B §6：无真实 embedding 校准证据 → 默认关闭；敏感条件回归；真实阈值仍未校准 |
| S6-AC-05 限流与计费可对账 | PASS | 本文件 §2：并发配额、崩溃回收、幂等、unknown 成本、对账分组 |
| S6-AC-06 降级质量成本报告 | **部分（stub）** | 本文件 §3：成功率/P95/Token/费用可比；降级质量与引用未在可复现数据集上重测 |

**阶段结论：S6 未全通过。** 未通过项只有 S6-AC-06 的"降级质量/引用"，原因是 LIVE 预算冻结为 0 元、当前无可复现的真实答案质量数据集；其余强制断言均通过。不把 stub 结果写成真实质量结论，也不以关闭缓存替代"缓存收益已验证"。

## 6. 迁移与在途

- `llm_usage_record` 新增 `attempt_no`/`cost_unknown`/`currency` 与唯一键 `(trace_id, attempt_no)`：`ddl-auto=update` 追加可空/带默认的列；历史行 `attempt_no` 为 NULL，唯一索引允许多个 NULL，不改写历史数据。
- 新增 `llm_quota_reservation` 表：仅追加，不迁移旧表；上线后首次请求才产生预占。
- 在途请求：预占过期（总 deadline + 60 s）由 `releaseExpired` 回收；usage 幂等键保证重放不重复计费。
- 本轮未执行任何库迁移脚本、未连在用库；H2 内存库证据不替代 MySQL 并发证据（见残余风险）。

## 7. 残余风险

1. **配额串行化只在单实例成立**：多实例部署需要 Redis/DB 行锁等外部协调，否则并发上限可能被突破。
2. **MySQL 并发/事务证据缺失**：本轮为 H2 内存库测试，未在隔离 MySQL 上复跑（S5 用过的隔离容器未在本轮启用）。
3. 内部重试的成本不可观测：同一候选的自动重试只会体现一次 usage，若供应商对失败请求也计费，账目会偏低（unknown 不适用于此场景）。
4. AC-06 的降级质量/引用未测，需真实答案质量数据集与授权后才能补齐。
5. `cost_unknown` 依赖价格表完整；新增模型未配单价会被如实标记 unknown，但不会被拦截。
