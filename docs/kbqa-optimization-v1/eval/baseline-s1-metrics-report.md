# S1 同协议未改造检索基线（s1-metrics-v1）

- 生成时间：2026-12-27T11:49:53.704798300Z
- 数据集版本：s1.0；K=5
- 检索实现：未改造 `KnowledgeBaseService.searchChunks` + memory 词法向量库（无 embedding、无 Prompt、无外部调用、成本 0）
- 命中口径：chunk 原文字符区间与证据行区间的重叠长度 ÷ 证据长度 ≥ 0.5，不用相似度冒充命中
- 多轮用例：各 turn 以换行拼接后执行一次 top-5 检索（分母仍为该 query 全部必需证据）
- nDCG：一个 chunk 占一个排名，取它首次覆盖证据中的最大 grade；同一证据只在首次命中处计一次
- 冻结数据未改，hash 见 `baseline-s1-metrics-manifest.json`

## 汇总

| 指标 | dev | holdout |
|---|---|---|
| 用例数 | 133 | 46 |
| 可答 / 拒答 | 123 / 10 | 41 / 5 |
| Recall@5 | 0.9959 | 1.0000 |
| Precision@5 | 0.2390 | 0.2585 |
| MRR@5 | 0.9424 | 0.8841 |
| nDCG@5 | 0.9347 | 0.8828 |
| 旧 Hit@5（文档级，另报） | 1.0000 | 1.0000 |
| 多跳完整覆盖 | 11 / 12 | 4 / 4 |
| 有任一命中证据的用例 | 123 | 41 |
| P95 延迟（ms，nearest-rank） | 8（n=133） | 4（n=46） |

## 覆盖与排除（不静默丢样本）

| 项 | dev | holdout |
|---|---|---|
| 零分母（无 grade≥2 证据，排除并单列） | 10 | 5 |
| IDCG=0（排除并单列） | 10 | 5 |
| 检索结果不足 K 的请求数 | 45 | 20 |

## 逐题轨迹

- dev：`baseline-s1-metrics-dev.jsonl`（133 行）
- holdout：`baseline-s1-metrics-holdout.jsonl`（46 行）

## 空间播种（按协议顺序，历史版本在前）

- travel（eval-travel）：travel-ota/refund-change-policy-v2/refund-change-policy（chunks=3）、travel-ota/customer-service-escalation（chunks=2）、travel-ota/regulatory-baseline（chunks=4）、ops/ticket-change-and-name-correction（chunks=2）、ops/hotel-cancellation-guarantee（chunks=2）
- ops（eval-ops）：ops/baggage-and-oversale（chunks=3）、ops/invoice-and-settlement（chunks=2）、ops/quality-audit-and-recording（chunks=1）、ops/privacy-data-request（chunks=2）
- member（eval-member）：ops/loyalty-and-coupon（chunks=2）
- service（eval-service）：ops/special-passenger-service（chunks=2）、ops/insurance-and-visa-assist（chunks=2）
- release（eval-release-v2）：release-manual-v1/release-manual（chunks=2）、release-manual-v2/release-manual（chunks=2）
- handbook（eval-handbook）：employee-handbook（chunks=3）

## 说明与限制

1. 这是**未改造检索**的对照，不是优化后成绩；词法检索没有同义词/语义能力，分数不能外推。
2. 每个空间只有 2–13 个 chunk，K=5 已覆盖相当比例；Recall 偏高主要来自语料规模小与查询-原文词面高度重合，不代表语义检索能力，也不能当作优化后的上限。
3. memory 向量库按插入顺序编号，同分并列时的先后取决于哈希表遍历顺序；本报告记录的是本次实际轨迹，重跑顺序在同环境内可复现。
4. 本批未做任何检索参数或 Prompt 调参，未访问 Holdout 调整任何东西。
5. 拒答/不可答用例只参与延迟与“不足 K”统计，不进入 Recall/Precision/MRR/nDCG 平均。
6. 人工逐题复核（S1-AC-02/04）不在本批范围内，本报告不替代人工结论。
