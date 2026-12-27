# S3-C 检索终评与真实组件证据

本目录保存 S3-C（[S3 plan](../../stages/s3-retrieval/plan.md)）的执行证据。实时状态与提交见
[ledger CP-044](../../ledger.md#cp-044)；本文件只汇总本批输入、命令、结果和限制，不另设状态源。

## 1. 范围与环境

- 授权：用户“授权进入s3，完整执行完”，含验收后本地 commit；不含 push/merge/tag/release/deploy，不含付费 LIVE。
- 代码基线：分支 `v1-s1-corpus-eval`，开工 HEAD `ee5adad`；已测源 hash 见 [tested-source.sha256](tested-source.sha256)。
- 评测环境：H2 内存库 + memory 词法向量库（与 S1 冻结协议同一评测壳），无 Prompt、无外部模型，成本 0 元。
- 真实组件环境：隔离容器 `s3-20261227-223500-mysql`（mysql:8.4，127.0.0.1:13306，tmpfs 数据目录）与
  `s3-20261227-223500-qdrant`（127.0.0.1:16333/16334）；用后按名删除，见 [environment/cleanup.json](environment/cleanup.json)。
  既有容器未操作，未创建命名卷或网络。

## 2. 命令

```powershell
# Dev 消融 + F 组（133 题 × 6 组）
.\mvnw.cmd -B test "-Dtest=S3AblationDevTest"

# 真实多页 PDF 分页
.\mvnw.cmd -B test "-Dtest=S3PdfPaginationTest"

# 隔离真实组件（MySQL 8.4 + Qdrant）
.\mvnw.cmd -B test "-Dtest=S3RealComponentsIT" "-Ds3.qdrant.port=16334" `
  "-Ds3.db.url=jdbc:mysql://127.0.0.1:13306/s3kb" "-Ds3.db.driver=com.mysql.cj.jdbc.Driver" `
  "-Ds3.db.user=root" "-Ds3.db.password=<本轮临时容器口令，容器已删除>" `
  "-Ds3.evidence=docs/kbqa-optimization-v1/evidence/s3-c" > docs/kbqa-optimization-v1/evidence/s3-c/real-components-run.txt

# Holdout 终评（只跑一次）
.\mvnw.cmd -B test "-Dtest=S3HoldoutFinalTest" "-Ds3.holdout.final=true" > docs/kbqa-optimization-v1/evidence/s3-c/holdout-run.txt

# 全量回归
.\mvnw.cmd -B test
```

容器口令为本轮临时容器的合成值，未写入仓库；容器已删除，不保留任何凭据。

## 3. 断言与结果

| 验收 | 证据 | 结果 |
|---|---|---|
| S3-AC-01 结构切分可定位 | `S3AblationDevTest`：structural 105 chunk 逐块对齐原文 `[charStart,charEnd)` 与 `contentHash`；`S3PdfPaginationTest`：三页合成 PDF 页码=区间重叠最多的页、三页全覆盖、缺失不编造 | 通过 |
| S3-AC-02 双路及 RRF | `S3RealComponentsIT`：真实 MySQL/Qdrant 上 dense 与 bm25 各自候选与分列分数、Qdrant 点数=chunk 数；hybrid 名次 1..n 且按 `1/(60+rank)` 单调；旧版本/越权空间候选 0 | 通过 |
| S3-AC-03 Rerank 有界可降级 | 单测（S3-B）+ `S3RealComponentsIT`：20 候选→≤8 输出、scope 不扩、重排异常回融合顺序且顺序不变、撤权后 hybrid+rerank 403；每候选 `rerankScore`/模型/耗时落证据 | 通过（语义型 Cross-Encoder 无预算，记 N/A 并列入限制） |
| S3-AC-04 Rewrite 条件保持 | S3-B 多轮/near-miss 条件 diff + 消融组：改写生效 4、回退 129、条件损伤 0（已生效改写逐条复核） | 通过 |
| S3-AC-05 消融可归因 | [retrieval-ablation-report.md](../../eval/retrieval-ablation-report.md)、6 份逐题 JSONL、[manifest](../../eval/retrieval-ablation-manifest.json)（数据/代码 hash、组配置、成本 0） | 通过 |
| S3-AC-06 最终质量延迟成本 | [retrieval-final-holdout-report.md](../../eval/retrieval-final-holdout-report.md)、[冻结 manifest](../../eval/retrieval-final-candidate-manifest.json)、Holdout 逐题轨迹 | 通过：预登记判据全部满足，默认切 `mode=hybrid` |

### 3.1 Dev 消融结论（负结果保留）

- dense：Recall 0.9959 / nDCG 0.9347；bm25：1.0000 / 0.9700；hybrid：1.0000 / 0.9490；
  hybrid+rerank：1.0000 / 0.9599；hybrid+rerank+rewrite：1.0000 / 0.9599；f-structural（dense 不变）：0.9851 / 0.9694。
- **G1 未通过**：结构切分 Recall Δ −0.0108 超出 −0.01，虽然 nDCG +0.0347；不采用结构切分。
- **G2 通过**：hybrid 相对 dense nDCG +0.0143、Recall 不降。
- **G3 处于阈值噪声带、不采用**：多次全新播种运行 Δ 落在 +0.0097～+0.0109（阈值 +0.01），
  原因是重排并列分按随机 `chunkId` 决出；预登记候选不含 rerank。
- **G4 安全性通过但无增益**：多轮子集 nDCG 1.0000→1.0000，按 D-04 保留“可选、默认关闭”。

### 3.2 Holdout 终评（只跑一次）

- 冻结候选：legacy + hybrid + rerank off + rewrite off，K=5。
- 46 题（可答 41 / 拒答 5）：Recall 1.0000、Precision 0.2585、MRR 0.8984、nDCG 0.8965、P95 7ms。
- 对照 S1 冻结 dense 基线：nDCG +0.0137、MRR +0.0143、Recall/Precision 不变、P95 +3ms。
- 预登记判据 H1–H4 与 G0 全部通过 → 默认切 hybrid；结构切分/rerank/rewrite 保持关闭。

## 4. 失败与修正（未隐藏）

1. `S3PdfPaginationTest` 首轮失败：PDFBox 抽取保留版式空白（`PAGE    ONE`），原样断言找不到标记；
   改为空白归一化比较，映射与页码口径未改。
2. `S3RealComponentsIT` 首轮失败 1 项：重排候选池是 20 而对照用了 top-5，误判“越界”；
   改为同一候选池（topK=20）对照，并加强 RRF 名次单调断言。产品代码未改。
3. 首轮真实组件语料过短（单 chunk），RRF 只有单候选；加长合成政策文本到 4–6 chunk 后重跑。
4. Dev 消融的 rerank 组跨运行抖动（见 3.1）；已在报告“测量重复性”登记，并据此不采用 rerank。

## 5. 限制

- 语义型 Cross-Encoder 与 LIVE 改写需 D-07 预算，本批 0 次外部调用，记 N/A。
- Holdout 数字来自与 S1 相同的评测壳（memory 词法向量），不是生产 embedding/Qdrant 的质量；
  生产环境的检索正确性由 `S3RealComponentsIT` 单独证明，二者不互相替代。
- Holdout 已暴露：后续研究须换未见测试集，不能在本集上调参；rerank 若要启用需先固定稳定 tie-break 并重新预登记。

## 6. 证据文件

| 文件 | 内容 |
|---|---|
| [retrieval-ablation-report.md](../../eval/retrieval-ablation-report.md) | Dev 6 组指标、G0–G4、重复性、采用决定 |
| [retrieval-ablation-manifest.json](../../eval/retrieval-ablation-manifest.json) | 数据/代码 hash、组配置、成本 |
| `eval/retrieval-ablation-*.jsonl` | 每组 133 行逐题候选与名次 |
| [retrieval-final-holdout-report.md](../../eval/retrieval-final-holdout-report.md) | 冻结候选、Holdout 指标、题型拆分、决定 |
| [retrieval-final-candidate-manifest.json](../../eval/retrieval-final-candidate-manifest.json) | 候选配置、预登记判据、数据/代码 hash |
| `eval/retrieval-final-holdout.jsonl` | Holdout 46 行逐题轨迹 |
| [real-components.json](real-components.json) | MySQL 8.4.13 版本/账号、chunk 空列、Qdrant 端口与 4 项事实 |
| [real-components-run.txt](real-components-run.txt) | 真实组件测试运行日志 |
| [holdout-run.txt](holdout-run.txt) | 消融重生成 + Holdout 唯一一次运行的日志 |
| [environment/cleanup.json](environment/cleanup.json) | 容器创建/删除清单与“未动既有资源”声明 |
| [tested-source.sha256](tested-source.sha256) | 已测源码 SHA256 |
