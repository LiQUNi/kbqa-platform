# S4-A 事实与引用协议：设计冻结与失败反例

本目录保存 S4-A（[S4 plan](../../stages/s4-answer-trust/plan.md)）的执行证据；实时状态见
[ledger CP-046](../../ledger.md#cp-046)。本批只做设计冻结、claim 标注与反例记录，**不实现校验器**，
也不把任何 S4 验收 ID 记为 PASS。

## 1. 范围与输入

- 授权：用户“授权完整执行s4，s5，按照计划完全完成后自动开始s6”，含批验收通过后的本地 commit；不含 push/merge/tag/release/deploy，不含付费 LIVE。
- 输入（只读）：`data/eval/evidence.jsonl`（73 条冻结证据）、`dev.jsonl/holdout.jsonl`（179 题）、S4 业务语料章节。
- 新增：D-05 冻结设计 [citation-validation.md](../../stages/s4-answer-trust/design/citation-validation.md)、
  claim 标注规范 [claim-annotation-guideline.md](../../eval/claim-annotation-guideline.md)、
  claim 事实集 [s4-claim-fact-set.jsonl](../../eval/s4-claim-fact-set.jsonl)、
  合成冲突材料 [synthetic-conflict-policy.md](../../stages/s4-answer-trust/data/synthetic-conflict-policy.md)。

## 2. 命令

```powershell
.\mvnw.cmd -B -Dtest="S4ClaimFactSetTest,S4CounterexampleProbeTest" `
  "-Ds4.evidence=docs/kbqa-optimization-v1/evidence/s4-a" "-Ds4.revision=$(git rev-parse --short HEAD)" test
```

## 3. 结果

| 项 | 结果 |
|---|---|
| `S4ClaimFactSetTest` | 2 项通过：19 样本 / 18 claim；状态覆盖 ANSWERED、CLARIFY、ABSTAIN、CONFLICT、ERROR；SUPPORTED claim 的数字与条件逐字命中冻结证据原文；冲突负例不引用 S1 语料 |
| `S4CounterexampleProbeTest` | 4 项通过（记录改造前行为）：引用不按 claim 过滤、模型失败仍写引用与 confidence、旧版本 chunk 直接成为引用、`QaResult` 无机器可判状态 |
| 外部调用/成本 | 0 次 / 0 元（纯本地单测，mock 网关，无检索外部依赖） |

反例原始观察：[counterexamples-before.json](counterexamples-before.json)。

## 4. 四个反例（改造前实测）

1. **真引用但假结论**：答案写“另行赔付全部住宿费”，证据只写全额退款 + 首晚房费 100%，服务仍为两条候选各写一条引用，没有任何 claim 支持性校验。
2. **生成失败伪装成功**：网关抛异常时答案为“回答生成失败，请稍后重试。”，但引用照常落库、confidence 照常计算（KI-08 仍成立）。
3. **旧版本引用**：检索结果里 `versionId=ver-old` 的 chunk 不重验活动版本，直接成为引用（`ChunkEligibility` 只在检索时生效，生成后不重验）。
4. **无状态契约**：`QaResult` 记录组件只有 messageId/answer/citations/confidence/retrievalScore/conversationId/scoreSource/confidenceBasis/rewrittenQuery/rewriteVersion，没有 `status/statusReason/claims`。

## 5. 判定（不提前记 PASS）

- S4-AC-01/02/03/04：本批只交付**设计冻结 + 反例**；断言未在运行路径实现，**不记 PASS**。
- S4-AC-05/06：未开始。
- 已知缺口：claim 事实集由 AI 依据冻结证据撰写（`annotator=AI-authored`），不是人工复核；人工抽检属用户本人。

## 6. 下一动作

S4-B：实现 claim 提取、引用校验（L0–L4）与 ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR 安全输出接线，
把本批 4 个反例翻转为正向断言。
