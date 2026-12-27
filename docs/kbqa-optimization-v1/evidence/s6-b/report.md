# S6-B 报告：韧性、Prompt 与缓存校准

对应 [S6 plan](../../stages/s6-model-governance/plan.md) S6-B；协议见 [model-gateway-policy.md](../../stages/s6-model-governance/design/model-gateway-policy.md)；状态见 [ledger CP-060](../../ledger.md#cp-060)。

## 1. 交付

| 文件 | 作用 |
|---|---|
| `gateway/GatewayErrorClassifier` | 错误分类（类型优先、消息次之、未知保守为不可重试）；`codeOf` 输出状态码/`TIMEOUT`/`DEADLINE_EXCEEDED` 等短码 |
| `gateway/GatewayDeadline` + `GatewayDeadlineExceededException` | 单请求总预算；预算用尽为不可重试 |
| `gateway/GatewayRetryPolicy` | 重试策略唯一来源（只重试可重试错误、200 ms 指数随机退避、单次尝试 RetryTemplate） |
| `gateway/CacheSensitivity` | 金额/日期/否定/版本敏感条件判定 |
| `gateway/ResilienceSupport` | 总预算重试、单次尝试超时取 `min(perAttempt, remaining)`、取消传播、`@PreDestroy` 关线程池 |
| `gateway/ResilienceConfig` | 重试判定改为分类器 + 随机指数退避 |
| `gateway/ModelGatewayImpl` | call/callEntity/stream 接 deadline 与分类；流式空闲/总时长、首片前备用、`CANCELLED` 记账 |
| `gateway/GatewayProperties` + `application.yml` | 新增 `total-deadline-seconds=45`、`stream-idle-timeout-seconds=10`、`stream-total-seconds=90`；缓存默认关闭 |
| `gateway/PromptTemplateService` | 发布前校验（非空、必需占位符、≤20 000 字符），`createVersion` 与 `activate` 双重校验 |
| `config/ChatModelFactory`、`config/AiConfig` | 模型层显式使用单次尝试 RetryTemplate，消除 Spring AI 默认 10 次隐藏重试 |
| `S6BResiliencePolicyTest` | 14 项行为测试（分类表/401/400/429/deadline/空闲超时/首片前备用/不重放/取消记账/半开限量/Prompt 校验与回滚/缓存敏感/单次尝试模板） |

## 2. 错误分类与重试（S6-AC-01）

| 输入 | 分类 | 实测 |
|---|---|---|
| `TransientAiException("429 …")` | RETRYABLE | 单候选 2 次；双候选 4 次（含备用） |
| `RuntimeException("503 …")` / `GatewayTimeoutException` / `connection reset` | RETRYABLE | 同上 |
| `NonTransientAiException("401 …")` | NON_RETRYABLE | **1 次**，不切备用 |
| `RuntimeException("400 …")` | NON_RETRYABLE | **1 次** |
| `maximum context length exceeded` | NON_RETRYABLE | 1 次（不被当成普通可重试错误） |
| `GatewayDeadlineExceededException` | NON_RETRYABLE | 停止后续候选 |
| `IllegalStateException("boom")` | NON_RETRYABLE | 1 次（未知异常保守处理） |
| `CancellationException` | CANCELLED | 停止重试与降级 |
| 包装异常 `RuntimeException(new NonTransientAiException("403"))` | NON_RETRYABLE | 沿 cause 链判定生效 |

`callEntity` 与 `call` 行为一致（401 → 1 次）；流式重试额外要求"未输出任何内容且错误可重试"。

## 3. 总预算与流式（S6-AC-01/02）

| 场景 | 期望 | 实测 |
|---|---|---|
| 单次尝试超时 1 s + 重试 2 次（无总预算时曾为 2009 ms） | 总预算 1 s 用尽即停 | **< 1900 ms 且不再发起第二次尝试** |
| `Flux.never()`（曾无限挂起） | 空闲 1 s 内由网关报超时 | `GatewayTimeoutException`，耗时 < 2500 ms |
| 流首片前上游失败（可重试） | 切备用模型 | 第 2 次订阅返回备用答案，客户端只看到一份答案 |
| 流已输出后失败 | 不重放、不切备用 | 只 1 次订阅，异常直接抛给下游 |
| 客户端 `take(1)` 断开 | 上游 cancel 且记账 `CANCELLED` | cancel=1；usage `outcome=CANCELLED` |
| 客户端截断后上游是否残留 | 不残留后台订阅 | 上游 `doOnCancel` 计数 1（无悬挂） |

## 4. 熔断半开（S6-AC-02）

- 打开条件沿用：10 次窗口、最少 5 次、失败率 50%、打开 30 s、半开允许 2 个探测。
- 半开限量实测：打开后等待，5 个并发请求同时打到上游的次数 **≤ 2**，其余快速失败；探测失败重新打开。
- 全失败时不生成假政策：`call` 返回固定降级话术、`callEntity` 抛 `GatewayInvocationException`、`stream` 返回错误信号。

## 5. Prompt 版本（S6-AC-03）

- `createVersion` 缺 `{context}` 或超过 20 000 字符 → 拒绝；`activate` 对历史坏版本同样拒绝（防止回滚坏模板）。
- 回滚 = 切 active 指针：`activate(v1)` 后 v1 内容不变、v2 仍保留在历史；没有修改既有版本内容的入口（内容不可变）。
- 每请求版本固定与 usage/cache 关联沿用 S2/S4 实现：`KbQaService` 渲染时冻结 `promptKey+version` 并写入 `GatewayRequest`；缓存按 `prompt_version` 等值过滤（`SemanticCacheServiceTest`、`S2` 证据）。
- 有意调整的旧断言：`PromptTemplateServiceTest` 两处模板内容补上 `{context}`/`{question}`，因为新增了发布校验；不是放宽断言而是补足模板必需变量。

## 6. 语义缓存（S6-AC-04）

- 敏感条件不缓存：`退款 199 元怎么算` → 既不查缓存也不写缓存；普通问题（`退票规则是什么`）仍走缓存路径。
- **校准证据不足 → 默认关闭**：本轮未获 LIVE/真实 embedding 授权，无法产出 near-miss 误命中率（D-07 §7.3 要求 ≥50 条 near-miss、误命中 ≤2%）。按 D-07 §7.4 将 `agent.gateway.cache.enabled` 默认改为 `false`；关闭只是性能退化，不影响正确性与权限隔离。
- 精确匹配维度（space/model/prompt key+version/cacheScope）代码保持不变；真实 Qdrant 复跑仍是跳过项，**不计入通过**。
- 残余：`SemanticCacheService` 单测覆盖 key/过滤/过期逻辑，但"真实 embedding 阈值 0.92 是否合适"未验证；在拿到真实 embedding 前缓存保持关闭。

## 7. 白名单外必要修复（按 AGENTS 记录）

| 文件 | 触发问题 | 因果链 | 最小范围 |
|---|---|---|---|
| `config/ChatModelFactory`、`config/AiConfig` | G2：模型层隐藏 10 次重试 | Spring AI `OpenAiChatModel` 默认注入 `RetryUtils.DEFAULT_RETRY_TEMPLATE`，与网关重试叠加 | 只加 `.retryTemplate(singleAttempt)` 两处（AiConfig 一处、工厂两处） |
| `application.yml` | 新增预算开关与缓存默认值 | 没有配置项就无法在部署时调整 deadline/流式上限；D-07 §7.4 要求无校准即关闭 | 只新增 3 个 key + 改 1 个默认值 |
| `gateway/GatewayProperties` | 承载上述配置 | 同上 | 只新增 3 个字段与 getter/setter |

未扩大产品范围：未新增网关、未接入新供应商、未改动权限/知识库逻辑。

## 8. 回归与 AC 判定

```powershell
.\mvnw.cmd -B test
# Tests run: 447, Failures: 0, Errors: 0, Skipped: 13
```

（13 项跳过为 LIVE-only：Qdrant 语义缓存等，按"跳过不记通过"处理；Surefire 汇总见 [full-suite.txt](full-suite.txt)，逐条原始日志约 1.3 万行未入库；`docs/.../eval/**` 被测试重写的产物已恢复。）

| 断言 | 判定 | 证据 |
|---|---|---|
| S6-AC-01 错误与重试有界 | **PASS** | 分类表 + 尝试次数 + deadline + 流式空闲/取消（本文件 §2/§3，`S6BResiliencePolicyTest`、`S6AErrorPolicyProbeTest`） |
| S6-AC-02 熔断降级可恢复 | **PASS** | 半开限量 ≤2、恢复路径、流中断不重放（§3/§4） |
| S6-AC-03 Prompt 版本与缓存一致 | **PASS** | 发布校验、回滚保历史、版本随请求/usage/缓存（§5） |
| S6-AC-04 语义缓存校准 | **PASS（关闭路径）** | 无真实 embedding 校准证据 → 默认关闭 + 敏感条件回归（§6）；真实阈值校准未做，属已知缺口 |
| S6-AC-05 限流与计费可对账 | 未开始 | S6-C |
| S6-AC-06 降级质量成本报告 | 未开始 | S6-C |

## 9. 残余风险

1. 流式"空闲 10 s"同时约束片间静默（Reactor 限制），对超长思考停顿的模型可能偏严；真实供应商下需按实测调参（本轮无 LIVE）。
2. 取消传播只保证 Reactor 订阅被取消；底层阻塞式 HTTP 是否立刻断开连接未用真实网络验证（mock 层无网络）。
3. 错误分类依赖异常类型与消息关键词；供应商若返回非标准结构，可能落入"未知→不可重试"，表现为不重试而非错误重试（保守方向）。
4. 缓存默认关闭意味着本轮不产生缓存收益数据；开启条件在 D-07 §7 已冻结。
5. 半开限量测试为 5 并发一次采样，不是概率意义上的并发风暴证明。
