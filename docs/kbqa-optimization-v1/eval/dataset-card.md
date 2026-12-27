# S1 数据集卡片（dataset-card）

本卡片记录 S1 数据集的事实性说明：来源构成、规模、覆盖、标注与复核状态、已知缺口和使用限制。状态更新只反映实际完成情况，未完成的部分明确写“未完成”，不以计划代替事实。协议规则见 [annotation-guideline](annotation-guideline.md)。

## 1. 定位与免责

- 业务定位：OTA 退改政策演示（D-01，ledger CP-019）。**所有制度性数字均为虚构测试数据或公开法规摘要，不代表任何企业真实政策，也不构成法律意见。**
- 不含真实客户数据、真实订单、真实个人信息；不声称真实企业接入。

## 2. 来源构成（S1-A 已登记）

| docKey | 文件 | 类型 | 版本 | 生命周期 | 说明 |
|---|---|---|---|---|---|
| employee-handbook | docs/demo-data/employee-handbook.md | simulated | unknown | current | 脱敏演示手册；账号权限、事件、文档管理 |
| release-manual-v1/release-manual | docs/demo-data/release-manual-v1/release-manual.md | simulated | 1.0 | historical | 发布冻结期 16:00 的历史版本 |
| release-manual-v2/release-manual | docs/demo-data/release-manual-v2/release-manual.md | simulated | 2.0 | current | 同名文档新版本（冻结期 18:00） |
| travel-ota/refund-change-policy-v1/refund-change-policy | docs/demo-data/travel-ota/refund-change-policy-v1/refund-change-policy.md | simulated | V1.0 | historical | 免服务费时限 48 小时 |
| travel-ota/refund-change-policy-v2/refund-change-policy | docs/demo-data/travel-ota/refund-change-policy-v2/refund-change-policy.md | simulated | V2.0 | current | 免服务费时限 72 小时 |
| travel-ota/customer-service-escalation | docs/demo-data/travel-ota/customer-service-escalation.md | simulated | unknown | current | P0/P1/P2 分级与纠错流程 |
| travel-ota/regulatory-baseline | docs/demo-data/travel-ota/regulatory-baseline.md | public-summary | unknown | current | 旅游法与在线旅游经营规定的摘要，保留 4 条公开链接，访问日期 2026-09-10 |

目录中的 `docs/demo-data/README.md` 与 `docs/demo-data/travel-ota/README.md` 是说明文件，不进入语料清单。同一文档家族的两个版本（release-manual、refund-change-policy）各自单独登记，用于版本冲突题。

逐份 hash、来源 URL、采集日期与 unknown 字段见 [corpus-manifest](../data/corpus-manifest.json)。

## 3. 规模

| 项 | 当前 | 目标 | 状态 |
|---|---|---|---|
| 文档数 | 7（其中 2 组是同家族的版本对） | 建议 20–40 | 低于建议值，缺口见第 5 节 |
| 文档家族 | 5 | — | — |
| 题目总数 | 6 条样例（S1-A），全量待 S1-B | 150–180（D-02） | 未完成（S1-B） |
| Dev / Holdout | 样例 4 / 2 | Holdout 25%–30% | 未完成（S1-B） |
| 可答 / 不可答 | 样例 5 / 1 | 不可答 ≥15 | 未完成（S1-B） |
| 证据条目 | 5 | — | 样例（S1-A） |

旧 `eval/eval_set.jsonl` 的 77 条题目作为复用来源（`source=existing-eval`），迁移时必须补齐证据定位与 qrels 后才能计入新协议；未补齐前不计入上表总量。

## 4. 覆盖矩阵（题型标签）

| 标签 | 要求 | 当前（样例） | 状态 |
|---|---|---|---|
| fact | ≥6 | 1 | 未完成 |
| policy | ≥6 | 3 | 未完成 |
| procedure | ≥6 | 1 | 未完成 |
| numeric | ≥6 | 5 | 未完成 |
| table | ≥6 | 0 | 未完成 |
| multi-hop | ≥10 | 0 | 未完成 |
| version-conflict | ≥10 | 0 | 未完成 |
| paraphrase | ≥6 | 0 | 未完成 |
| trap | ≥6 | 0 | 未完成 |
| no-answer | ≥15 | 1 | 未完成 |
| multi-turn | ≥6 | 0 | 未完成 |

## 5. 已知缺口

1. 文档数 7 份（5 个家族），低于建议 20–40；S1-B 将在模拟标志下新增纯合成政策文档以承载独立证据（D-01 补充），新增文档不会包含真实企业资料。
2. 题量尚未达到 150–180；不得用批量生成未核验题目填补。
3. 表格类与多轮类题目当前为零，需要新的语料片段（表格、上下文依赖提问）支撑。
4. 公开来源仅 1 份摘要（4 条链接），第三方政策页未做快照；如需扩充公开语料，必须保留采集日期与链接，未核验部分标 unknown。
5. 历史版本语料仅 2 个家族；版本冲突题的上限受此约束。

## 6. 人工复核状态

| 项 | 值 |
|---|---|
| 独立人工复核人 | 用户本人（D-02，CP-019） |
| 已复核题数 | 0 |
| 首轮通过率 | 未计算（无复核样本） |
| AI 审阅 | 与人工复核分开统计，不计入上表 |

在用户完成逐条确认前，任何验收都不得声明“已人工复核”。复核清单在 S1-B 产出后生成。

## 7. 拆分与泄漏控制

- 拆分单位：文档家族 + 相似问题簇（3-gram Jaccard ≥ 0.8 视为同簇）。
- Holdout 冻结后只用于最终评估；调参只读 Dev。
- 冻结 hash 记录在 `data/eval/split-manifest.json`（S1-B 生成）。
- 当前仅有 2 条 Holdout 样例且未冻结（`holdoutAccess.frozen=false`），因此尚无冻结后的泄漏面；S1-B 冻结时同时登记访问规则与文件 hash。

## 8. 使用限制

1. 数据集只用于本项目评测与演示，不用于对外宣称企业能力或生产质量。
2. 旧 77 题历史 Hit@5 与新协议 Chunk 级 Recall@5 不可直接比较。
3. 模拟语料的数字不得写入任何对外材料作为真实政策。
4. 评测运行需隔离环境与独立账号；LIVE 调用受预算限制（S1 上限 10 元）。

## 9. 版本

| 字段 | 值 |
|---|---|
| datasetVersion | s1.0（未冻结，S1-B 冻结） |
| protocolVersion | s1-annotation-v1 / s1-metrics-v1 |
| 更新日期 | 2026-12-27（S1-A） |
