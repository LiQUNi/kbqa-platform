# S4-B 引用/主张校验与安全输出接线

对应 [S4 plan](../../stages/s4-answer-trust/plan.md) S4-B；状态见 [ledger CP-048](../../ledger.md#cp-048)。

## 1. 改动范围

| 文件 | 职责 |
|---|---|
| `kb/trust/CitationValidator` | L0 存在性 + L1 当前性（复用 `ChunkEligibility`）+ L2 权限，失败 fail-closed 并给码 |
| `kb/trust/ClaimExtractor` | 确定性抽取带数字/期限/条件/结论动词的 claim；剥离 `[1]` 引用标记；附加型分句单独成 claim |
| `kb/trust/ConflictDetector` | 同权威互斥：不同文档 + ≥4 字公共中文锚点 + 同单位数值不同 → 冲突 |
| `kb/trust/AnswerTrustEvaluator` | 固定顺序汇总：生成失败 → 版本被替代 → 引用非法/无权限 → 无证据 → 冲突 → claim 支持性 → ANSWERED |
| `kb/entity/CitationClaim` + repository | claim 边只追加落库（message/space/chunk/version/区间/support/failureCode） |
| `kb/entity/Citation` | 新增 `validation`/`failureCode`；历史 null 按 UNVERIFIED |
| `kb/entity/KbMessage` | 新增 `answer_status`/`status_reason` |
| `kb/KbQaService` | 生成后调用校验；失败引用留档但不作为已验证依据；claim 边持久化；状态写入消息 |
| `kb/KbQaController` | 响应新增 `status/statusReason/claims`，引用新增 `validation/failureCode`；历史接口保留 |
| `static/index.html` | 按状态显示横幅（CLARIFY/ABSTAIN/CONFLICT/ERROR），不把非 ANSWERED 显示成正常答案 |

无新增检索路径、无图库/消息总线、无模型自评；判定全部进程内确定性计算。

## 2. 命令与结果

```powershell
.\mvnw.cmd -B test
# Tests run: 398, Failures: 0, Errors: 0, Skipped: 13（13 为 LIVE-only 探针，非本次范围）
```

S4 直接测试：

| 测试类 | 项数 | 覆盖 |
|---|---|---|
| `S4ClaimFactSetTest` | 2 | 19 样本标注自洽、数字/条件逐字命中冻结证据 |
| `ClaimExtractorTest` | 7 | 单位/HH:MM/引用标记剥离/拒答跳过/绝对与分档标记 |
| `CitationValidatorTest` | 5 | 存在、空间、版本、无权限 |
| `AnswerTrustEvaluatorTest` | 10 | 五状态 + 推导 + 冲突 + 版本被替代 |
| `S4BTrustWiringTest` | 2 | 状态写消息、claim 边落库、旧字段保留 |
| `S4CounterexampleProbeTest` | 4 | S4-A 四个反例翻转 |
| `KbQaServiceTest` | 20 | 既有问答行为回归 |

## 3. 反例翻转（after 证据）

原始观察：[counterexamples-after.json](counterexamples-after.json)（对应 before 见 [s4-a](../s4-a/counterexamples-before.json)）：

| 反例 | 改造前 | 改造后实测 |
|---|---|---|
| 真引用假结论 | 引用照写、无状态 | `ABSTAIN(UNSUPPORTED_CLAIM)`，claim 边标 `UNSUPPORTED` |
| 生成失败 | 答案失败但引用/confidence 照旧、HTTP 200 成功形态 | `ERROR(GENERATION_FAILED)`，状态写入消息 |
| 旧版本引用 | 旧版本直接成为引用 | `ABSTAIN(VERSION_SUPERSEDED)`，引用不进入已验证列表，留档 `FAIL/VERSION_NOT_CURRENT` |
| 无状态契约 | 无 status/claims | 新增 `status/statusReason/claims`，旧字段保留 |

## 4. 判定

- S4-AC-01（校验器/状态机）：实现与单测具备，**单测级 PASS**；未做人工抽检，不宣称准确率。
- S4-AC-02（claim 边与原文定位）：数字/条件逐字命中、失败边落库具备；`charStart/charEnd` 依赖 chunk 定位字段，缺失时为 null（不编造），该子项**部分覆盖**。
- S4-AC-03（安全退出分类）：NO_EVIDENCE/UNSUPPORTED/VERSION_SUPERSEDED/CONDITION_EXPANDED/MANUAL_REVIEW/INVALID_CITATION/GENERATION_FAILED 已覆盖；WRONG_PREMISE/OUT_OF_SCOPE 枚举存在但未在运行路径自动识别（留待人工/后续），**部分覆盖**。
- S4-AC-04（冲突不合成）：合成冲突样本 `CONFLICT`，不择优、不合成。
- S4-AC-05（质量闭环）/S4-AC-06（E2E 兼容）：S4-C 执行，本批不记 PASS。

## 5. 已知限制

- 支持的判定是词面/数字/倍数规则，不是语义推理：同义改写（“六十天” vs “60 天”）会判不支持而安全退出（偏保守）。
- 算术推导只允许 2–12 倍且需“每满/累计/起赔”上下文，不做跨文档拼数字。
- 逗号并列的附加型 claim 依赖“另行/额外/此外/同时”等标记；无标记的隐藏新事实可能漏检。
- 未做人工抽检与真实模型质量评估；置信度仍是检索分档，不是答案概率。
