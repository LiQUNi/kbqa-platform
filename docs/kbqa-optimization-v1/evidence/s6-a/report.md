# S6-A 报告：D-07 冻结与故障反例

对应 [S6 plan](../../stages/s6-model-governance/plan.md) S6-A；协议正文见 [model-gateway-policy.md](../../stages/s6-model-governance/design/model-gateway-policy.md)；状态见 [ledger CP-058](../../ledger.md#cp-058)。

## 1. 交付

| 文件 | 作用 |
|---|---|
| `stages/s6-model-governance/design/model-gateway-policy.md` | 冻结 D-07：允许模型/预算、错误分类、超时与总预算、流式与取消、熔断、Prompt 版本、缓存敏感条件、配额与成本单位、现状差距 |
| `src/test/java/com/kbqa/gateway/S6AErrorPolicyProbeTest.java` | 8 项故障探针：429/401/400/超时/流挂起/取消/隐藏重试/callEntity |
| `evidence/s6-a/probe-run.txt` | 原始运行输出（`[S6A-PROBE]` 行 + Surefire 汇总） |

## 2. D-07 冻结要点（摘录）

- **LIVE 预算 0 元**：本轮只用本地 stub，0 次外部调用、0 元费用；真实付费调用需用户另行批准。
- **错误分类**：429/5xx/网络超时/`TransientAiException` 可重试；401/403/400/404/413/422/上下文超限/`NonTransientAiException`/未知异常不重试；401/403 连备用也不切。
- **预算**：单次尝试 30 s、请求总 deadline 45 s、流首字节 10 s、流总 90 s、每模型 2 次尝试、单请求总尝试 ≤ 4、退避 200 ms×2^(n-1)+0–100 ms 抖动。
- **流式**：首字节前可重试/切备用；首字节后不重放、返回明确中断状态；取消必须传播且仍落 usage。
- **Prompt**：内容不可变、只新增版本；发布前校验；每请求冻结 key+version；回滚=切指针。
- **缓存**：scope/epoch/知识/Prompt/模型精确匹配；金额、日期、否定、时效词直接不缓存；near-miss 误命中率 ≤ 2%，拿不出真实 embedding 校准证据则默认关闭。
- **计量**：token；CN¥；微元（1e-6 元）；单价 微元/百万 token；未知单价记 `cost_unknown` 不写 0；usage 幂等键 `(trace_id, attempt_no)`；配额 200 000 token/用户/日、1 000 000 token/空间/日。

## 3. 探针实测（改造前现状）

命令：

```powershell
.\mvnw.cmd -B -Dtest=S6AErrorPolicyProbeTest test
# Tests run: 8, Failures: 0, Errors: 0, Skipped: 0
```

| 场景 | 输入 | 期望（D-07） | 实测 | 结论 |
|---|---|---|---|---|
| 401 鉴权失败（2 候选） | `NonTransientAiException("401 …")` | 1 次尝试，不切备用 | **4 次**（2 候选 × 2 次） | 违反：不可重试错误被重试且切了备用 |
| 400 请求非法（单候选） | `NonTransientAiException("400 …")` | 1 次 | **2 次** | 违反：不可重试错误被重试 |
| 429 限流（单候选） | `TransientAiException("429 …")` | 2 次 | **2 次** | 符合（对照基线） |
| 同步超时预算 | 每次调用 sleep 1500 ms，timeout=1 s、retry=2 | 总耗时接近 1 次超时（共享 deadline） | **2009 ms**（2×timeout） | 违反：无共享 deadline |
| 流式首字节 | `Flux.never()` | 10 s 内由网关报首字节超时 | **877 ms** 内无任何网关超时，仅由下游 `take(400ms)` 截断 | 违反：无首字节超时/总时长上限 |
| 流式取消 | 下游 `take(1)` 截断 | 上游 cancel 传播 | **cancel=1** | 符合（基线能力，修复不得破坏） |
| 隐藏重试 | `RetryUtils.DEFAULT_RETRY_TEMPLATE` + `ChatModelFactory` 构建的 ChatModel | 单次尝试模板 | **maxAttempts=10**，且 ChatModel 复用同一实例 | 违反：真实尝试数最大可放大到 4×10 |
| callEntity 401（2 候选） | 同上 | 1 次 | **4 次** | 违反：结构化调用同样重试不可重试错误 |

说明：探针只证明“网关自身策略”的行为，不联网、不调用真实模型；`ChatModelFactory` 的断言只构建对象并反射读取 `retryTemplate` 字段，未发出任何网络请求。

### 3.1 受影响回归

```powershell
.\mvnw.cmd -B -Dtest="com.kbqa.gateway.*Test,com.kbqa.kb.KbQaServiceTest" test
# Tests run: 108, Failures: 0, Errors: 0, Skipped: 7
```

7 项跳过全部是 `SemanticCacheQdrantTest`（需要真实 Qdrant，`@EnabledIfSystemProperty` 门槛），按“跳过不记通过”处理；原始输出见 [affected-regression.txt](affected-regression.txt)。本批没有修改任何 `src/main` 代码，回归用于确认新增探针不影响既有网关/问答行为。

## 4. 现状差距 → 修复映射

| 编号 | 差距 | 证据 | 修复批次 |
|---|---|---|---|
| G1 | `retryExceptions(Exception.class)`：401/403/400 也被重试 | 探针 1/2/8 | S6-B |
| G2 | 未指定 Spring AI retryTemplate，隐藏 10 次尝试 | 探针 7 | S6-B |
| G3 | 超时在重试内部，无共享总 deadline | 探针 4 | S6-B |
| G4 | 流式无首字节超时/总时长上限 | 探针 5 | S6-B |
| G5 | 流式无备用模型 | 代码核对（`stream` 只用 `candidates.get(0)`） | S6-B |
| G6 | `Future.cancel(true)` 是否终止上游 HTTP 未验证 | 代码核对（`ResilienceSupport.callWithTimeout`） | S6-B 补证据 |
| G7 | Prompt 无发布前校验、无内容不可变测试 | 代码核对（`PromptTemplateService`） | S6-B |
| G8 | 缓存无敏感条件判断，0.92 阈值未校准 | 代码核对（`SemanticCacheService`/`ModelGatewayImpl.usableCache`） | S6-B |
| G9 | usage 无 `attempt_no`/`cost_unknown`/币种；未配单价按 0 记 | 代码核对（`LlmUsageRecord`、`PricingCalculator`） | S6-C |
| G10 | 无配额预占/结算/释放与过期预占恢复 | 代码核对（无相关类） | S6-C |

G5/G6/G7/G8/G9/G10 的“代码核对”是只读源码事实，其行为证据分别在 S6-B/S6-C 补齐；本批不为它们记 PASS。

## 5. 验收映射（本批只到设计子断言）

| 断言 | 本批状态 | 说明 |
|---|---|---|
| S6-AC-01 错误与重试有界 | 部分（设计 + 反例） | 分类表与预算冻结；反例已实测，修复在 S6-B |
| S6-AC-02 熔断降级可恢复 | 部分（设计） | 熔断参数沿用现有实现；流式中断/恢复证据待 S6-B |
| S6-AC-03 Prompt 版本与缓存一致 | 部分（设计） | 协议冻结；不可变校验与并发切换证据待 S6-B |
| S6-AC-04 语义缓存校准 | 部分（设计） | 敏感条件与误命中预算冻结；校准报告待 S6-B |
| S6-AC-05 限流与计费可对账 | 未开始 | S6-C |
| S6-AC-06 降级质量成本报告 | 未开始 | S6-C |

**本批不把任何 S6-AC 记为 PASS。**

## 6. 环境与限制

- 单 JVM、Maven Surefire 单元测试，H2/mock；未启动仓库现有 compose，未连接在用库/卷。
- LIVE 模型调用 0 次、外部费用 0 元；D-07 的预算上限属于“若将来批准 LIVE”的约束，不是已发生费用。
- 隐藏重试结论来自 Spring AI 1.0.0 的实际类（`RetryUtils` 默认模板 maxAttempts=10），已在本仓库依赖版本上实测，不是文档推测。
- 探针耗时依赖 `Thread.sleep`/`take(Duration)`，断言阈值留了 2× 余量，避免 CI 抖动误报。

## 7. 下一步（S6-B）

按 [plan](../../stages/s6-model-governance/plan.md) S6-B：错误分类落地（含 4xx 不重试）、总 deadline、熔断半开限流验证、流式首字节超时与首字节前备用、Prompt 版本不可变与发布校验、缓存敏感条件与误命中校准；完成后把本报告第 3 节中标注“违反”的探针期望值改为协议值并保留修复前后对照。
