# S1 数据集卡片（dataset-card）

本卡片记录 S1 数据集的事实性说明：来源构成、规模、覆盖、标注与复核状态、已知缺口和使用限制。状态只反映实际完成情况，未完成的部分明确写“未完成”。协议规则见 [annotation-guideline](annotation-guideline.md)。

## 1. 定位与免责

- 业务定位：OTA 退改政策演示（D-01，ledger CP-019）。**所有制度性数字均为虚构测试数据或公开法规摘要，不代表任何企业真实政策，也不构成法律意见。**
- 不含真实客户数据、真实订单、真实个人信息；不声称真实企业接入。

## 2. 来源构成

| docKey | 类型 | 版本 | 生命周期 | 说明 |
|---|---|---|---|---|
| employee-handbook | simulated | V1.0 | current | 脱敏演示手册；账号权限、事件、文档管理（2026-12-28 正文补登版本标识） |
| release-manual-v1/release-manual | simulated | 1.0 | historical | 发布冻结期 16:00 的历史版本 |
| release-manual-v2/release-manual | simulated | 2.0 | current | 同家族现行版（冻结期 18:00） |
| travel-ota/refund-change-policy-v1/refund-change-policy | simulated | V1.0 | historical | 免服务费时限 48 小时 |
| travel-ota/refund-change-policy-v2/refund-change-policy | simulated | V2.0 | current | 免服务费时限 72 小时 |
| travel-ota/customer-service-escalation | simulated | V1.0 | current | P0/P1/P2 分级与纠错流程（2026-12-28 正文补登版本标识） |
| travel-ota/regulatory-baseline | public-summary | V1.0（摘要版本） | current | 旅游法与在线旅游经营规定摘要，4 条公开链接，访问日期 2026-09-10 |
| ops/baggage-and-oversale | simulated | V1.0 | current | 行李额、超重费、超售与延误赔付 |
| ops/hotel-cancellation-guarantee | simulated | V1.2 | current | 取消违约金、担保预付、到店无房 |
| ops/invoice-and-settlement | simulated | V2.1 | current | 发票时限、退款到账、对账 |
| ops/loyalty-and-coupon | simulated | V3.0 | current | 会员等级、积分、优惠券叠加 |
| ops/privacy-data-request | simulated | V1.1 | current | 个人信息请求时限与例外 |
| ops/special-passenger-service | simulated | V1.0 | current | 特殊旅客申请时限与承运限制 |
| ops/insurance-and-visa-assist | simulated | V1.0 | current | 保险生效、理赔协助、签证时限 |
| ops/ticket-change-and-name-correction | simulated | V2.0 | current | 改签费用、更名与误机 |
| ops/quality-audit-and-recording | simulated | V1.0 | current | 录音留存、质检抽样与导出 |

9 份 `ops/*` 文档为 S1-B 新增的纯合成政策文档（D-01 补充授权），每份正文首行含虚构声明。逐份 hash、来源 URL、日期与 unknown 字段见 [corpus-manifest](../data/corpus-manifest.json)。

## 3. 规模（S1-B 冻结；2026-12-28 复核修订后）

| 项 | 实际值 | 建议/要求 | 状态 |
|---|---|---|---|
| 文档数 | 16 | 建议 20–40 | 低于建议值，缺口见第 5 节 |
| 文档家族 | 14 | — | 两个家族各有历史/现行版本对 |
| 题目总数 | 179 | 150–180（D-02） | 达标（修订未增删题目） |
| Dev / Holdout | 133 / 46（Holdout 25.7%） | 25%–30% | 达标 |
| 可答 / 不可答 | 166 / 13 | 不可答 ≥15 | **未达标（13）**，原因见第 5 节 |
| 证据条目 | 77 | — | 覆盖 15 份入库文档 |
| qrels | 166 个查询 / 188 条引用 | 可答题至少 1 条 grade≥2 | 达标 |

旧 `eval/eval_set.jsonl` 的 77 条题目未迁移进新协议（缺证据定位与 qrels），未计入上表；迁移须逐题补证据后再入册。

## 4. 覆盖矩阵（题型标签，多标签允许重复计数）

| 标签 | 要求 | 实际 | 状态 |
|---|---|---|---|
| fact | ≥6 | 6 | 达标 |
| policy | ≥6 | 66 | 达标 |
| procedure | ≥6 | 27 | 达标 |
| numeric | ≥6 | 100 | 达标 |
| table | ≥6 | 17 | 达标 |
| multi-hop | ≥10 | 14 | 达标（trav-007 按第 3 轮建议移除该标签） |
| version-conflict | ≥10 | 12 | 达标 |
| paraphrase | ≥6 | 6 | 达标 |
| trap | ≥6 | 8 | 达标 |
| no-answer | ≥15 | 13 | **未达标**（trav-022、rel-012 由不可答改可答） |
| multi-turn | ≥6 | 6 | 达标（执行需 S1-C 的 runner 多轮支持） |

## 5. 已知缺口

1. 文档 16 份，低于建议 20–40；补文档会引入新的模拟内容，是否继续扩语料需用户决定，不擅自扩。
2. 公开来源仅 1 份摘要（4 条链接），无第三方页面快照；摘要与法规原文的逐条比对未做，标 unknown 的字段不猜测。
3. 历史版本家族只有 2 个（release-manual、refund-change-policy），版本冲突题上限受此约束。
4. 多轮题 6 条已标注 `turns`，但现有 EvalRunner 只支持单轮；S1-C 需补多轮执行能力，否则该题型只有标注、没有运行证据。
5. **不可答 13 条，低于 ≥15 门槛**：两处可答性判错被用户纠正后（trav-022、rel-012）自然下降，未为凑门槛保留错判或临时造题；是否补 2 条语料确实未覆盖的不可答题（会改变题目总数并需再复核）待用户决定。
6. 用户第 1 轮已判 179 条（通过 102 / 修改 75 / 拒绝 2）、第 2 轮复判 77 条（通过 67 / 修改 10 / 拒绝 0）、第 3 轮 10 条（通过 8 已确认 / 修改 2 已修订）、第 4 轮 2 条（通过 2 已确认）；77 条改动项全部复判通过，**S1-AC-02 已记 PASS（2026-12-29）**；AC-04 的 `no-answer` 覆盖仍未达标（13 < 15）。
7. 指标实现与对照重跑未随本轮修订重跑（S1-C 产物仍是修订前 s1.0 数字）。

## 6. 人工复核状态

| 项 | 值 |
|---|---|
| 独立人工复核人 | 用户本人（D-02，CP-019；判定材料自述冲突见 review-record §2） |
| 第 1 轮已判定 | 179 / 179（通过 102 / 修改 75 / 拒绝 2），一致率 57.0% |
| 第 2 轮复判 | 77 条改动项（通过 67 / 修改 10 / 拒绝 0），复判通过率 87.0% |
| 第 3 轮复判 | 10 条：通过 8（**已由用户本人确认**）/ 修改 2 / 拒绝 0 |
| 第 3 轮后再修订 | 2 条（trav-007、htl-015，`annotationRevision`→4） |
| 第 4 轮复判 | 2 条：通过 2 / 修改 0 / 拒绝 0（**已由用户本人确认**） |
| 数据改动累计 | 第 1 轮 70 条 + 第 2 轮 10 条 + 第 3 轮 2 条（＋6 条仅修工作单展示，数据未变） |
| 判定来源 | [review-verdicts-s1.jsonl](review-verdicts-s1.jsonl)（`round=1..4` 共 268 行，10 行带用户确认字段） |
| AC-02 结论 | **PASS（2026-12-29 结项）**：179 条逐题审阅完成，77 条改动项全部复判通过 |

明细与自测覆盖见 [review-record](review-record.md)，修订前逐条清单见 [review-checklist.html](review-checklist.html)。AC-02 已记 PASS；S1-AC-04 的 `no-answer` 覆盖 13 条低于 ≥15，**未达标**（按用户决定不补题），故 S1“数据与复核”类验收不能整体宣告通过。

## 7. 拆分与泄漏控制

- 拆分单位：文档家族 + 相似问题簇；同家族的历史版与现行版同侧。
- 近重复检查：问题文本去标点后 3-gram Jaccard ≥ 0.8 判为同簇，脚本跨 Dev/Holdout 校验，当前 0 命中（rel-013 已因同考点重复在修订中换题）。
- 冻结：`holdoutAccess.frozen=true`，`frozenAt=2026-12-27`；dev.jsonl 与 holdout.jsonl 的文件 hash 记录在 `split-manifest.json`，校验器逐字节比对。2026-12-28 因用户复核修订更新了这两个 hash，旧值与原因记在 `holdoutAccess.revisionReason`。
- 访问规则：调参、Prompt 与检索策略调整只读 Dev；Holdout 仅用于最终评估。若发生泄漏，登记事实并另建未见集。

## 8. 使用限制

1. 仅用于本项目评测与演示，不用于对外宣称企业能力或生产质量。
2. 旧 77 题历史 Hit@5 与新协议 Chunk 级 Recall@5 不可直接比较。
3. 模拟语料数字不得写入对外材料作为真实政策。
4. 评测运行需隔离环境与独立账号；LIVE 调用受预算限制（S1 上限 10 元）。

## 9. 版本

| 字段 | 值 |
|---|---|
| datasetVersion | s1.0（2026-12-27 冻结；2026-12-28 第 1 轮修订 70 条、2026-12-29 第 2 轮修订 10 条，见 review-record §4） |
| protocolVersion | s1-annotation-v1 / s1-metrics-v1（K=5） |
| 语料快照 | corpusVersion s1.0（16 份文档；3 份补版本标识行后重算 sha256） |
| 生成方式 | `evidence.jsonl` 由 [build-section-evidence.mjs](tools/build-section-evidence.mjs) 从 `evidence-sections.json` 机械生成，不手改 |
| 校验 | `validate-dataset.mjs`（0 错误）与 `--self-test`（24 个 fixture＝23 负例＋1 基线，全部符合预期） |
| 指标产物 | **S1-C 基线已按修订后数据重跑（2026-12-29）**：Dev 133 条（可答/拒答 125/8）、Recall@5 0.9760、MRR@5 0.9240、nDCG@5 0.9058、P95 9ms；Holdout 46 条，Recall@5 1.0000、nDCG@5 0.8869；manifest 记录新数据 hash。**S3-C 消融（`retrieval-ablation-*`）与 S4 质量（`answer-quality-*`）仍为修订前数字，本批未重跑** |
