# S3 检索消融报告（Dev，协议 s1-metrics-v1）

- 生成时间：2026-12-27T14:50:40.345446300Z
- 数据集版本：s1.0；K=5；用例：Dev 133（Holdout 不参与选型）
- 环境：H2 内存库 + memory 词法向量库；无 Prompt、无外部模型、无付费调用，成本 0 元
- 命中口径：chunk 原文区间与证据行区间重叠率 ≥ 0.5（沿用 S1 协议，不用相似度冒充命中）
- 归因方法：每次只改变一个变量；F 组只换切分，dense 通道与数据不变
- 默认值：只有终评（Holdout）通过后才切检索模式，其余保持 legacy/off/off；见 §3 与终评报告

## 1. 五组消融 + F 组

| 组 | 切分 | 检索 | 重排 | 改写 | 用例 | Recall@5 | Precision@5 | MRR@5 | nDCG@5 | 多轮 nDCG@5 | P95 (ms) |
|---|---|---|---|---|---|---|---|---|---|---|---|
| dense | legacy | dense | off | off | 133 | 0.9959 | 0.2390 | 0.9424 | 0.9347 | 1.0000(4) | 11（n=133）|
| bm25 | legacy | bm25 | off | off | 133 | 1.0000 | 0.2439 | 0.9959 | 0.9700 | 1.0000(4) | 14（n=133）|
| hybrid | legacy | hybrid | off | off | 133 | 1.0000 | 0.2423 | 0.9634 | 0.9490 | 1.0000(4) | 22（n=133）|
| hybrid-rerank | legacy | hybrid | local | off | 133 | 1.0000 | 0.2439 | 0.9824 | 0.9599 | 1.0000(4) | 19（n=133）|
| hybrid-rerank-rewrite | legacy | hybrid | local | rule-v1 | 133 | 1.0000 | 0.2439 | 0.9824 | 0.9599 | 1.0000(4) | 14（n=133）|
| f-structural | structural | dense | off | off | 133 | 0.9851 | 0.2146 | 0.9722 | 0.9694 | 0.8155(4) | 3（n=133）|

### 1.1 质量问题定位（不静默丢样本）

| 组 | 可答/拒答 | 零分母 | 不足 K | 多证据完整覆盖 | 有任一命中 | 改写生效/回退 | 条件损伤 |
|---|---|---|---|---|---|---|---|
| dense | 123 / 10 | 10 | 45 | 11 / 12 | 123 | — | — |
| bm25 | 123 / 10 | 10 | 75 | 12 / 12 | 123 | — | — |
| hybrid | 123 / 10 | 10 | 45 | 12 / 12 | 123 | — | — |
| hybrid-rerank | 123 / 10 | 10 | 45 | 12 / 12 | 123 | — | — |
| hybrid-rerank-rewrite | 123 / 10 | 10 | 45 | 12 / 12 | 123 | 4 / 129 | 0 |
| f-structural | 123 / 10 | 10 | 0 | 8 / 12 | 123 | — | — |

### 1.2 F 组：固定窗口 vs 结构化切分（检索/模型不变）

- legacy 切分 chunk 数：34（文档 15）
- structural 切分 chunk 数：105（文档 15）
- 两套空间同名加后缀、同一向量库、同一 dense 通道；只改切分策略

## 2. 采用门（D-04 冻结，实验前）

| 门 | 规则 | 实测 | 结论 |
|---|---|---|---|
| G1 结构切分 | legacy→structural（dense 不变）：Recall ≥ legacy−0.01 且 nDCG ≥ legacy+0.02 | Recall 0.9959→0.9851（Δ-0.0108），nDCG 0.9347→0.9694（Δ+0.0347） | 未通过 |
| G2 Hybrid+RRF | dense→hybrid（同切分）：Recall ≥ dense−0.01 且 nDCG ≥ dense+0.01 | Recall 0.9959→1.0000（Δ+0.0041），nDCG 0.9347→0.9490（Δ+0.0143） | 通过 |
| G3 Rerank | hybrid→hybrid+rerank：nDCG ≥ hybrid+0.01，Recall 不降 >0.01，P95 增量 ≤100ms | nDCG 0.9490→0.9599（Δ+0.0109），Recall 1.0000→1.0000（Δ+0.0000），P95 22→19ms（Δ-3ms） | 通过 |
| G4 Rewrite | 条件损伤 = 0，且多轮子集 nDCG 不低于原 query（hybrid+rerank）；无增益则默认关闭 | 条件损伤 0，多轮 nDCG 1.0000→1.0000（n=4），增益=无 | 通过 |

G0 正确性硬门：候选/最终上下文里旧版本、越权空间、未就绪版本 = 0；由 `S3AblationDevTest` 逐题断言（每条候选的 versionId 必须等于该文档播种的活动版本）与真实组件测例共同覆盖。

### 2.1 测量重复性

- dense / hybrid / f-structural 组在两次全新播种运行中指标一致（dense nDCG 0.9347、hybrid 0.9490、structural 0.9694）。
- hybrid+rerank 组的并列分按 `chunkId`（每次播种新生成的 UUID）决出，跨“全新播种”运行有 ±0.001 级抖动：
  多次同配置运行（含本轮）的 G3 Δ 落在 +0.0097～+0.0109，跨 +0.01 阈值，即**结果在阈值两侧摆动**。
- 因此 G3 不判为稳健通过：rerank 本阶段不采用（预登记 Holdout 候选也不含 rerank）；
  若要启用，需先把并列 tie-break 固定为跨运行稳定的键（而不是随机 UUID），并在未暴露的测试集上重新预登记。

## 3. 采用决定（本批）

- `agent.kb.chunking=structural`：未达门，保持默认
- `agent.kb.retrieval.mode=hybrid`：达门，可切换（最终由 S3-AC-06 Holdout 确认）
- `agent.kb.retrieval.rerank=local`：达门但结果跨阈值摆动，不采用（理由见 §2.1）
- `agent.kb.rewrite.enabled=true`：安全性通过但无增益，保持默认关闭

- G4：条件保持与多轮子集均未退化，但相对原 query 无增益；按 D-04 保留“可选、默认关闭”。
- G3：nDCG 增量在 +0.01 阈值附近（多次同配置运行落在 +0.0097～+0.0109，并列顺序噪声可使其在阈值两侧），判为不稳健、不采用；原因与复现方式见本报告“测量重复性”。
- 未通过的门保持默认；本轮仅 `retrieval.mode` 在终评后切为 hybrid，其余增强（结构切分、rerank、rewrite）保留为可配置项、不做默认切换。
- 终评后默认：`chunking=legacy`、`retrieval.mode=hybrid`、`rerank=off`、`rewrite.enabled=false`；回退方式是改配置，不改 DB 事实。

## 4. 逐题轨迹

- dense：`retrieval-ablation-dense.jsonl`（133 行）
- bm25：`retrieval-ablation-bm25.jsonl`（133 行）
- hybrid：`retrieval-ablation-hybrid.jsonl`（133 行）
- hybrid-rerank：`retrieval-ablation-hybrid-rerank.jsonl`（133 行）
- hybrid-rerank-rewrite：`retrieval-ablation-hybrid-rerank-rewrite.jsonl`（133 行）
- f-structural：`retrieval-ablation-f-structural.jsonl`（133 行）

## 5. 限制

1. memory 向量库是词法余弦，不是真实 embedding；dense 数字不代表语义能力，不能外推。
2. 每空间 2–13 个 chunk，K=5 覆盖比例高，Recall 接近上限，差值要看 nDCG 与逐题轨迹。
3. `rule-v1` 改写是字面包含判定，不做同义/指代消解；多轮用例按“上一条用户消息 + 当前问题”改写。
4. 本报告只跑 Dev；Holdout 按 [S3-AC-06](retrieval-final-holdout-report.md) 只对预登记候选跑一次。
