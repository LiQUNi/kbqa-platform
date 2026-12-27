# S3 终评：预登记候选在冻结 Holdout 上的结果

- 生成时间：2026-12-27T14:40:14.312210600Z
- 协议：s1-metrics-v1；K=5；Holdout 46 题（只跑一次）
- 环境：H2 内存库 + memory 词法向量库；无 Prompt、无外部模型、成本 0 元
- 选型依据：Dev 消融与 G1–G4，见 [retrieval-ablation-report.md](retrieval-ablation-report.md)；Holdout 不参与选型、不回调阈值

## 1. 冻结候选

| 项 | 值 |
|---|---|
| chunking | legacy |
| retrievalMode | hybrid |
| rerank | off |
| rewrite | false |
| k | 5 |
| embedding | memory-lexical（评测壳，非生产 embedding） |
| prompt | none |
| selection | Dev 消融：仅 G2 达门，因此只切 retrieval.mode |

## 2. 与同协议 dense 基线对照（Holdout）

| 指标 | dense 基线（S1 冻结） | 候选 | Δ |
|---|---|---|---|
| Recall@5 | 1.0000 | 1.0000 | +0.0000 |
| Precision@5 | 0.2585 | 0.2585 | +0.0000 |
| MRR@5 | 0.8841 | 0.8984 | +0.0143 |
| nDCG@5 | 0.8828 | 0.8965 | +0.0137 |
| P95（ms） | 4.0000 | 7.0000 | +3.0000 |

- 候选：可答 41 / 拒答 5；零分母 5；不足 K 20
- 基线口径来自 [baseline-s1-metrics-report.md](baseline-s1-metrics-report.md)（同一协议、同一语料）

## 3. 题型/标签拆分（标签可多选，一题多标签分别计入）

| 标签 | 用例 | 可答 | Recall@5 | nDCG@5 |
|---|---|---|---|---|
| policy | 20 | 20 | 1.0000 | 0.9631 |
| numeric | 23 | 23 | 1.0000 | 0.9022 |
| procedure | 8 | 8 | 1.0000 | 0.7969 |
| multi-hop | 4 | 4 | 1.0000 | 0.7099 |
| no-answer | 5 | 0 | N/A | N/A |
| trap | 3 | 3 | 1.0000 | 1.0000 |
| table | 6 | 6 | 1.0000 | 0.8770 |
| multi-turn | 2 | 2 | 1.0000 | 0.8155 |

## 4. 预登记判据（运行前冻结）

| 判据 | 规则 | 实测 | 结论 |
|---|---|---|---|
| G0 正确性 | 旧版本/越权空间/未就绪候选 = 0 | 逐题断言 0 反例 | 通过 |
| H1 nDCG 不降 | 候选 nDCG@5 ≥ dense 基线 0.8828 | 0.8965（Δ+0.0137） | 通过 |
| H2 Recall 不显著下降 | 候选 Recall@5 ≥ dense 基线 − 0.01 | 1.0000（Δ+0.0000） | 通过 |
| H3 延迟 | P95 增量 ≤ 100ms（基线 4ms） | P95 7ms（Δ+3ms） | 通过 |
| H4 成本 | 外部模型调用 = 0，成本 = 0 元 | 0 / 0 | 通过 |

G0：候选里旧版本、越权空间、未就绪版本 = 0，由 `S3HoldoutFinalTest` 逐题断言。

## 5. 决定

- 全部预登记判据通过：`agent.kb.retrieval.mode` 默认切到 `hybrid`；`chunking=legacy`、`rerank=off`、`rewrite.enabled=false` 保持不变。
- 本阶段外部模型调用与成本均为 0；未访问付费模型。

## 6. 限制

1. Holdout 数字来自与 S1 基线相同的评测壳（H2 + memory 词法向量库），不是生产 Qdrant/embedding 质量；
2. 语料规模小、K=5 覆盖比例高，Recall 接近上限，差异主要看 nDCG/MRR 与逐题轨迹；
3. Holdout 已暴露，后续若继续研究须换未见测试集，不能在本集上调参；
4. 逐题轨迹见 `retrieval-final-holdout.jsonl`；冻结配置与 hash 见 `retrieval-final-candidate-manifest.json`。
