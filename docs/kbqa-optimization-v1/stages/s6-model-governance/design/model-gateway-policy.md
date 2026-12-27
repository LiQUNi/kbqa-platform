# 模型网关错误、超时、Prompt 与缓存协议（D-07 冻结）

对应 [S6-A](../plan.md)；状态与实测差距见 [ledger CP-058](../../../ledger.md#cp-058) 与 [S6-A 报告](../../../evidence/s6-a/report.md)。本文件冻结 **D-07** 的技术内容：允许模型与预算、错误可重试分类、超时/重试/总预算、流式与取消、Prompt 版本、语义缓存敏感条件、配额与成本单位。

**授权边界**：用户本轮授权是“完整执行 S4、S5，随后自动开始 S6”，没有批准付费 LIVE 调用。因此本节冻结的 **LIVE 预算为 0 元**：S6 全部证据只允许本地 stub/故障注入产生，任何真实付费调用需要用户另行批准具体金额与每日上限。冻结数值属于实现内技术决定；预算/成本单位若需变更，按 [decisions](../../../decisions.md) D-07 重新登记，不改写本文件历史。

## 1. 允许模型、主备与预算

| 项 | 冻结内容 |
|---|---|
| 允许模型 | 只允许 `agent.gateway.routes` 中配置的模型：`kb_qa` 主 `deepseek-v4-pro`、备 `deepseek-v4-flash`；`default_chat` 主 `deepseek-v4-flash`，无备用 |
| 不在允许清单 | 任何未写入路由的模型、任何“自动发现”的供应商、客户端自带 Key 指定的未知模型（仅 `allow-client-model-key=true` 且显式带上时旁路，不落库） |
| LIVE 预算 | **0 元**。S6 只用本地 stub；真实调用需另批预算与额度 |
| 若将来批准 LIVE 的单请求成本上限 | 200 000 微元（0.20 元 CN¥），超出即不发起调用并返回明确错误 |
| 若将来批准 LIVE 的单用户每日上限 | 5 000 000 微元（5.00 元 CN¥），按日切分、按用户聚合 |
| 备用启用条件 | 仅在错误被判定为“可跨模型恢复”（见 §2）时启用；`routeType=FALLBACK` 必须落库，禁止把降级答案伪装成主模型答案 |
| 备用质量门 | 备用模型的答案仍必须通过 S4 引用/claim 校验与 S5 权限过滤；备用不得绕过 `ABSTAIN`。质量对比见 S6-C 报告，未达门不启用备用 |

## 2. 错误分类（冻结表）

分类依据是**异常类型优先、状态码/关键词次之**，未知异常一律保守处理为不可重试，避免重试风暴。

| 条件 | 分类 | 动作 |
|---|---|---|
| HTTP 429（限流） | RETRYABLE | 同模型退避重试；耗尽后按“可跨模型恢复”切备用 |
| HTTP 500/502/503/504、上游 5xx 无结构体 | RETRYABLE | 同上 |
| 连接超时、读超时、连接重置、`GatewayTimeoutException`（网关层超时） | RETRYABLE | 同上 |
| `TransientAiException`（Spring AI 语义的瞬时错误） | RETRYABLE | 同上 |
| HTTP 401/403（凭据失效/无权限） | NON_RETRYABLE | **不重试、不切备用**（同一渠道同一凭据，换模型无意义），直接失败并留痕 |
| HTTP 400/404/405/413/422、参数校验失败、模型名非法 | NON_RETRYABLE | 不重试、不切备用，返回明确错误 |
| 上下文超限（`context_length_exceeded` 等） | NON_RETRYABLE | 不自动截断重试；由业务侧决定缩短输入后重新发起（新请求、新 trace） |
| `NonTransientAiException` | NON_RETRYABLE | 不重试、不切备用 |
| 用户取消 / 订阅 dispose | CANCELLED | 中止，不重试、不切备用，usage 记 `CANCELLED` |
| 其它未识别异常 | NON_RETRYABLE | 不重试；留痕并返回降级话术/明确错误 |

“不重试”包含**隐藏重试**：Spring AI 的 `OpenAiChatModel` 默认注入 `RetryUtils.DEFAULT_RETRY_TEMPLATE`（10 次尝试，仅对 `TransientAiException` 重试，指数退避从 2 s 起）。这不属于本网关预算，必须显式替换为“单次尝试”模板，否则真实尝试次数 = 网关尝试 × 10。

## 3. 超时、重试与总预算

| 项 | 冻结值 | 说明 |
|---|---|---|
| 单次尝试超时（per-attempt） | 30 s（`agent.gateway.timeout-seconds`） | 包住**一次**真实调用；HTTP 层 60 s 必须大于它 |
| 请求总 deadline | 45 s（新增 `agent.gateway.total-deadline-seconds`） | `call`/`callEntity`/`stream` 共享；每次尝试前检查剩余预算，不足即停止 |
| 流式首字节超时 | 10 s（新增 `agent.gateway.stream-idle-timeout-seconds`） | 首字节前可按预算降级/切备用 |
| 流总时长上限 | 90 s（新增 `agent.gateway.stream-total-seconds`） | 到时主动中止，返回明确中断状态 |
| 每模型尝试上限 | 2（1 次初始 + 1 次重试，`retry-max-attempts=2`） | 重试次数不随候选数放大 |
| 退避 | 200 ms × 2^(n-1)，抖动 0–100 ms | 抖动避免同刻重试叠加 |
| 单请求总尝试上限 | 候选数 × 每模型尝试上限 = 2 × 2 = 4 | 任何路径不得超过；超出即降级 |
| 取消传播 | dispose/中断后 100 ms 内不再发起新调用，且不得在后台保留挂起的上游调用 | 线程池任务必须可中断，超时后 `cancel(true)` 并核对上游已终止 |

## 4. 流式与取消语义

1. **首字节前**：可按 §2/§3 重试或切备用，客户端尚未收到内容。
2. **首字节后**：任何错误/中断都**不得**重新订阅上游拼接第二个答案；必须结束本次流并返回明确中断状态（SSE 错误帧 + 服务端 `outcome=INTERRUPTED`），不透明重放。
3. **取消**：客户端断开 → 上游订阅被 cancel，usage 仍要落一条（`outcome=CANCELLED`，按已产出 token 计），不能整块漏记。
4. 主备全部失败：`call` 返回固定降级话术；`callEntity` 抛 `GatewayInvocationException`；`stream` 返回错误帧。三者都不生成假政策。

**S6-B 实现口径（更严格，不放宽冻结值）**：Reactor 的 `timeout` 无法只约束"首片"而不约束片间间隔，因此 `stream-idle-timeout-seconds=10` 同时作为**首片超时与片间静默上限**；除它之外仍有 `stream-total-seconds=90` 兜底。片间超过 10 s 即判定为挂起并中断，这与"返回明确中断状态"一致。

## 5. 熔断与半开

| 项 | 冻结值（沿用现有实现） |
|---|---|
| 窗口 | COUNT_BASED，10 次 |
| 最小样本 | 5 次 |
| 打开阈值 | 失败率 50% |
| 打开时长 | 30 s |
| 半开探测 | 最多 2 个并发探测，其余快速失败并走备用/降级 |

半开期间不得因为“探测失败”立刻无限重开探测：探测次数计入 §3 的尝试上限。

## 6. Prompt 版本协议（S6-AC-03）

1. **内容不可变**：只允许“新增版本”（`version = max + 1`，默认 inactive），没有修改既有版本内容的入口；发现不一致按新版本纠正。
2. **发布前验证**：模板非空、必需占位符（`{context}`/`{question}`）存在、长度 ≤ 20 000 字符；不通过不允许 activate。
3. **每请求固定版本**：渲染时冻结 `promptKey + promptVersion` 并随 `GatewayRequest` 传入；usage 与缓存条目都记录该版本。
4. **回滚 = 指针切换**：`activate(旧版本)` 切换 active 指针，历史版本保留；旧版本缓存因 `prompt_version` 等值过滤自然 miss，不删除历史条目也不需要恢复旧权限。
5. 并发切换：切换后新请求使用新版本；切换瞬间的在途请求保留其渲染时的版本，不重渲染。

## 7. 语义缓存协议（S6-AC-04）

1. **精确匹配维度**：`space_id` + `model_id` + `prompt_key` + `prompt_version` + `cache_scope`（知识版本+权限指纹）全部等值；任何一项不同即 miss。
2. **敏感条件不缓存**（命中也不复用、写入也跳过）：
   - 金额/价格：`¥`/`￥`/`元`/`块`/`折`/百分比 + 数字；
   - 日期/时效：`YYYY-MM-DD`、`X月X日`、`今天/明天/昨天/本周/下周/最近N天`、`生效/截止/有效期`；
   - 否定：`不`/`未`/`没有`/`除…外`/`非`；
   - 版本/标准变更：`最新/新规/现行/旧版`。
3. **误命中预算**：Dev 校准集 ≥ 50 条 near-miss（同领域不同事实），near-miss 误命中率 ≤ 2%，paraphrase 召回仅作参考不作收益承诺。
4. **拿不出证据就关闭**：没有真实 embedding 的校准证据（或校准不达标）时，默认 `agent.gateway.cache.enabled=false`；缓存关闭只是性能退化，不得影响答案正确性。

## 8. 配额、计量与成本单位（S6-AC-05）

| 项 | 冻结内容 |
|---|---|
| 计量单位 | token（prompt/completion/total 分别记） |
| 币种 | CN¥（人民币） |
| 金额单位 | 微元（1 元 = 1 000 000 微元），整数存储 |
| 单价单位 | 微元 / 百万 token（`pricing.models.*.prompt-per-million`） |
| 配额 | 每用户每日 200 000 token；每空间每日 1 000 000 token（预占 → 结算 → 释放） |
| 未知单价 | 记 `cost_unknown=true`，**不写 0 冒充已知成本**；报告单列 unknown 数量 |
| usage 幂等键 | `(trace_id, attempt_no)` 唯一；重复持久化不新增行，真实多次尝试不漏计 |
| 费用分类 | 重试、备用、Judge 分开统计（`route_type` + `attempt_no` + `outcome`） |
| 失败请求 | 分母包含失败请求；另列成功请求成本 |
| 预占恢复 | 过期预占（超过总 deadline + 60 s 未结算）由恢复任务释放，不永久占用配额 |

## 9. 现状差距（探针实测，详见 [S6-A 报告](../../../evidence/s6-a/report.md)）

| 编号 | 现状 | 与冻结协议的冲突 | 修复批次 |
|---|---|---|---|
| G1 | `RetryConfig.retryExceptions(Exception.class)` | 401/403/400 等不可重试错误也被重试 | S6-B |
| G2 | `OpenAiChatModel.builder()` 未指定 retryTemplate | 隐藏 10 次尝试，真实尝试数不可控 | S6-B |
| G3 | 超时在重试内部，每次尝试各 30 s | 无共享总 deadline，最坏 4 × 30 s | S6-B |
| G4 | 流式无首字节超时/总时长上限 | 上游挂起时请求无限等待 | S6-B |
| G5 | 流式无备用模型 | 主模型不可用直接失败 | S6-B |
| G6 | 网关层超时用 `Future.cancel(true)`，上游 HTTP 是否终止未验证 | 可能残留后台调用 | S6-B（补证据） |
| G7 | `PromptTemplateService` 无“发布前校验”，无内容不可变测试 | S6-AC-03 未被证明 | S6-B |
| G8 | 缓存无敏感条件判断，阈值 0.92 未校准 | 金额/日期/否定问题可能误命中 | S6-B |
| G9 | `LlmUsageRecord` 无 `attempt_no`/`cost_unknown`/币种；未配置单价按 0 记 | 无法对账、未知成本被写成 0 | S6-C |
| G10 | 无配额预占/结算/释放，无过期预占恢复 | S6-AC-05 未被证明 | S6-C |

## 10. 不做什么

- 不建第二网关、不引入消息队列/事件总线、不做多实例分布式限流（单实例内存桶，残余风险登记）。
- 不自动切换未知付费供应商；不把客户端自带的 Key 落库或打印。
- 不通过调低 spec 的方式让断言通过；降级质量不达标就不启用降级。
- 不把相似度当答案概率；缓存收益不写成已实现事实。

## 11. 复核方式

本协议的每一条都以 S6-A/§9 与 S6-B/S6-C 的行为测试对照：错误分类表（stub 抛出 429/401/400/5xx/超时）、attempt 轨迹与总 deadline、流式中断与取消、Prompt 发布/回滚并发切换、缓存 near-miss 校准、配额并发与崩溃恢复。仅设计文本不构成 PASS。
