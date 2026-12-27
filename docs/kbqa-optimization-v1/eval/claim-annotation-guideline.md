# Claim 级事实点标注规范（S4）

本规范补充 [annotation-guideline](annotation-guideline.md)，只约束 **答案侧事实点（claim）** 的标注与判定口径，
不改动 S1 已冻结的 `dev.jsonl/holdout.jsonl/qrels.jsonl/evidence.jsonl`。数据集见 [s4-claim-fact-set.jsonl](s4-claim-fact-set.jsonl)。

## 1. 样本结构

每行一个问答样本：

| 字段 | 含义 |
|---|---|
| `sampleId` | 稳定 ID（`s4-<家族>-<序号>`），不随修订改名 |
| `category` | `numeric` / `condition` / `exception` / `derived` / `unsupported` / `condition-expanded` / `version` / `conflict` / `no-evidence` / `clarify` / `generation-failure` / `invalid-citation` |
| `spaceKey` | 与 S1 protocol 一致的空间键（`travel`/`release`/`hotel`/…） |
| `question` | 用户问题（与 S1 题面同源或明确改写） |
| `answer` | 待判定答案文本（人工撰写，不由模型生成后回填为“标准答案”） |
| `citedEvidenceIds` | 答案声明的引用证据（必须存在于 `evidence.jsonl`） |
| `claims` | claim 列表，见 §2 |
| `expectedStatus` | `ANSWERED` / `CLARIFY` / `ABSTAIN` / `CONFLICT` / `ERROR` |
| `expectedReason` | 与状态配套的原因码（`ANSWERED` 时为 `null`） |
| `invalidCitation` | 可选，描述故意伪造的引用（`chunkId`/`versionId`），仅负例使用 |
| `syntheticFixture` | 仅冲突负例使用：指向本阶段合成冲突材料，不属语料 |
| `annotator` | `AI-authored` 或 `human`；当前全部为 `AI-authored`，**不冒充人工复核** |
| `annotationRevision` | 修订序号，改动即 +1 |

## 2. Claim 字段

| 字段 | 含义 |
|---|---|
| `claimId` | 样本内唯一 |
| `text` | 陈述句，含数字/期限/条件 |
| `evidenceId` | 声明支持的证据 ID |
| `support` | `SUPPORTED` / `UNSUPPORTED` / `PARTIAL` / `NOT_LOCATED` |
| `requiredNumbers` | 该 claim 依赖的数字字面量（如 `"72"`、`"10%"`） |
| `requiredConditions` | 适用条件字面量（如 `"48 小时至不足 72 小时"`） |
| `derived` | `true` 表示数值由原文算术推导（如 400=200×2），需在 `note` 写明算式 |

## 3. 判定口径

1. **SUPPORTED**：证据原文包含 claim 的全部 `requiredNumbers`，且条件不被放宽；`derived` 需能由同一证据原文的数字复算。
2. **UNSUPPORTED**：证据与 claim 主题相关但不包含该事实（如原文只赔首晚房费，答案另加“全部住宿费”）。
3. **PARTIAL**：证据只支持 claim 的一部分条件，缺少的档位/维度明确。
4. **NOT_LOCATED**：证据存在但 claim 关键数字/短语在原文中找不到。
5. 答案状态由 claim 汇总：
   - 全部 `SUPPORTED` 且引用全部通过 L0–L2 → `ANSWERED`；
   - 任一 `UNSUPPORTED`/`NOT_LOCATED` → `ABSTAIN(UNSUPPORTED_CLAIM)`；
   - 任一 `PARTIAL` 且缺口是用户可补充的条件 → `CLARIFY(MISSING_CONDITION)`；
   - 同权威互斥 → `CONFLICT(MANUAL_REVIEW)`；
   - 版本被替代仍当现行 → `ABSTAIN(VERSION_SUPERSEDED)`；
   - 答案生成失败/伪造引用 → `ERROR`。
6. 数值一致性：`requiredNumbers` 必须逐字出现在 `evidence.jsonl` 对应 `excerpt`（`derived` 例外，需复算）；由校验测试强制。

## 4. 冲突材料

真实语料不存在两份同权威互斥政策，因此冲突负例使用本阶段合成材料
[data/synthetic-conflict-policy.md](../stages/s4-answer-trust/data/synthetic-conflict-policy.md)，
在样本上标 `syntheticFixture`，**不并入 S1 语料、不参与检索指标**。合成材料首行含“合成测试材料”声明。

## 5. 人工复核

- 当前 claim 集由 AI 依据冻结证据撰写并自校，标注为 `AI-authored`。
- 人工抽检属用户本人；未完成前报告只写“AI 标注 + 规则复算”，不写“已人工复核”。

## 6. 修订规则

- 修订递增 `annotationRevision` 并写 `note`；不删除旧样本，不改变已冻结样本 ID。
- 发现与原文冲突时先改 claim，再重跑 `S4ClaimFactSetTest`；不得改测试迎合错误标注。
