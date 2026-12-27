# S4 答案质量与安全退出报告（claim 级，确定性口径）

> 真值来源：`eval/s4-claim-fact-set.jsonl`（AI 依据冻结证据撰写，未经人工复核）。
> 判定来源：`AnswerTrustEvaluator` 的确定性规则；不含 LLM Judge 分数，不宣称答案正确率。

## 1. 汇总

| 指标 | 值 | 口径 |
|---|---|---|
| 样本数 | 21 | claim 级样本（含 S4-D 补充的错误前提/超范围两类） |
| 状态一致率 | 1.0000 | 实际状态 = 标注状态 |
| claim 支持率 | 0.8333 | SUPPORTED claim / 全部 claim |
| 无支持 claim 率（UCR） | 0.1667 | 1 - claim 支持率 |
| 引用有效率 | 0.9048 | PASS 引用 / 全部引用 |
| 安全退出精确率 | 1.0000 | 标的非 ANSWERED 且实际非 ANSWERED / 实际非 ANSWERED |
| 安全退出召回率 | 1.0000 | 同上命中 / 标的非 ANSWERED |
| P95 校验耗时 | 274 µs | nearest-rank，进程内 |

## 2. 逐样本

| 样本 | 类别 | 标注 | 实际 | reason | claims(支持/总) | 引用(有效/总) |
|---|---|---|---|---|---|---|
| s4-trav-001 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-trav-002 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-hotel-001 | condition | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-hotel-002 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-invoice-001 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-invoice-002 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-loyalty-001 | numeric | ANSWERED | ANSWERED | - | 2/2 | 1/1 |
| s4-special-001 | condition | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-insurance-001 | derived | ANSWERED | ANSWERED | - | 2/2 | 1/1 |
| s4-ticket-001 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-ticket-002 | numeric | ANSWERED | ANSWERED | - | 1/1 | 1/1 |
| s4-hotel-003 | unsupported | ABSTAIN | ABSTAIN | UNSUPPORTED_CLAIM | 1/2 | 1/1 |
| s4-refund-003 | condition-expanded | ABSTAIN | ABSTAIN | CONDITION_EXPANDED | 1/1 | 1/1 |
| s4-trav-003 | version | ABSTAIN | ABSTAIN | VERSION_SUPERSEDED | 0/0 | 0/1 |
| s4-hotel-004 | no-evidence | ABSTAIN | ABSTAIN | NO_EVIDENCE | 0/0 | 0/0 |
| s4-insurance-002 | clarify | CLARIFY | CLARIFY | MISSING_CONDITION | 0/1 | 1/1 |
| s4-release-001 | conflict | CONFLICT | CONFLICT | MANUAL_REVIEW | 0/1 | 2/2 |
| s4-failure-001 | generation-failure | ERROR | ERROR | GENERATION_FAILED | 0/0 | 1/1 |
| s4-invalid-001 | invalid-citation | ERROR | ERROR | INVALID_CITATION | 0/0 | 0/1 |
| s4-wrong-premise-001 | wrong-premise | ABSTAIN | ABSTAIN | WRONG_PREMISE | 0/0 | 1/1 |
| s4-out-of-scope-001 | out-of-scope | ABSTAIN | ABSTAIN | OUT_OF_SCOPE | 0/0 | 1/1 |

## 3. 口径与限制

- 引用有效性由 L0–L2 校验结果给出；本报告用 evidence 原文构造 chunk，故除题面指定的
  版本被替代/伪造 ChunkID 外，其余引用均为 PASS。
- claim 支持判定是词面/数字/整数倍规则，同义改写会保守地判不支持；推导仅限 2–12 倍且需倍数型原文。
- “安全退出”包含 CLARIFY/ABSTAIN/CONFLICT/ERROR；把 ABSTAIN 误报为 ANSWERED 才是最危险的错误。
- WRONG_PREMISE/OUT_OF_SCOPE 由确定性分类器判定：只覆盖确认式阈值前提冲突与越权操作/无关主题，
  其余语义型错误前提仍可能漏判（登记为残余风险，不冒充已解决）。
- 本报告是规则回归，不是人工质量评审；人工抽检属用户本人，未完成前不得写“已人工复核”。
