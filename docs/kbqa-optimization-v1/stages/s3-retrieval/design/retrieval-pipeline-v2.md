# 检索管线 v2 与 D-04 冻结（S3-A 设计批）

本文件是 S3 的设计冻结件，对应 [CP-037](../../../ledger.md#cp-037)。它冻结 **D-04**（检索设施、预算、收益门）、Chunk 结构契约、双路/RRF/Rerank/Rewrite 的边界与降级规则。

冻结时间：2026-12-27（实验**之前**，先冻结后跑，不按结果改门）。实时成绩仍只写 [ledger](../../../ledger.md)。

## 1. D-04 决定

### 1.1 BM25 设施选择

| 备选 | 结论 | 理由 / 代价 |
|---|---|---|
| Lucene（内存目录） | 不采用 | 新增依赖与索引生命周期、需要单独的目录持久化/重建协议；当前语料规模（每空间 ≤ 数十 chunk）用不上它的能力 |
| Qdrant sparse vector | 不采用 | 需要 sparse 编码器与外部写入一致性协议；S2 刚把“外部写 + 核对”收口，再引入一种投影会放大在途/回滚风险 |
| **进程内 BM25（DB active chunk 为数据源）** | **采用** | 零新增依赖、确定性、无第二套外部索引；BM25 是派生打分，DB 仍是 chunk/版本/授权 owner；空间级现算，规模上限按 1 万 chunk/空间约束 |

约束（冻结）：

- 数据源只能是“经 `isCurrentChunk` 复核的 active chunk”，不得直接读向量索引或客户端声明。
- 不持久化倒排表：每次按空间现算，避免新增一份需要失效/对账的派生存储。
- 若单空间 active chunk 数超过 10,000，BM25 通道自动关闭并记录 `bm25-disabled-scale`（走 dense），不返回未完成排序的结果。

### 1.2 参数（冻结）

| 项 | 值 |
|---|---|
| BM25 | `k1=1.2`，`b=0.75`，`idf=ln(1+(N-df+0.5)/(df+0.5))` |
| 分词 | CJK 连续串切 bigram（单字串保留单字）；字母数字串小写后整体作为一项；标点丢弃 |
| 通道候选数 | dense 20、bm25 20（每通道独立 top-20，K 输出 5） |
| RRF | `k=60`，`score=Σ 1/(60+rank)`，rank 从 1 起；同 chunk 只计首次（最佳）rank |
| RRF tie-break | 依次比较：denseRank（有值优先、小者优先）→ bm25Rank → chunkId 字典序 |
| Rerank | 候选 ≤ 20（按 RRF 顺序截断），输出 8，硬 deadline 200ms/请求 |
| Rewrite | 最多引用上 1 条用户消息；仅“追问触发词”时改写；失败/越权/条件损伤一律回原 query |
| K | 协议固定 5（`s1-metrics-v1`），不因本阶段改变 |

### 1.3 质量/延迟/成本预算与收益门（实验前冻结）

基线（S1 同协议，legacy 固定窗口 + memory 词法 dense，见 `eval/baseline-s1-metrics-report.md`；**2026-12-29 按 S1 复核修订后的数据重跑**）：Dev Recall@5 0.9760、MRR@5 0.9240、nDCG@5 0.9058、P95 9ms；Holdout Recall@5 1.0000、nDCG@5 0.8869。（修订前值：Dev Recall@5 0.9959、nDCG@5 0.9347、P95 8ms；Holdout nDCG@5 0.8828。本文件下方引用的消融数字仍来自修订前数据，S3-C 未随该修订重跑。）

采用门（全部满足才允许把该增强设为默认；任何一条不满足 = 不采用，并在报告保留负结果）：

- **G0 正确性硬门**：候选/最终上下文里旧版本、越权空间、未就绪版本 = 0；映射不可定位的证据数 = 0。
- **G1 结构切分**（对 legacy，同一检索通道不变）：Dev `Recall@5 ≥ legacy − 0.01` 且 `nDCG@5 ≥ legacy + 0.02`；chunk 原文字符范围/内容 hash 100% 可解析。
- **G2 Hybrid+RRF**（对同切分的 dense）：Dev `Recall@5 ≥ dense − 0.01` 且 `nDCG@5 ≥ dense + 0.01`。
- **G3 Rerank**（对同切分 Hybrid）：Dev `nDCG@5 ≥ hybrid + 0.01`，`Recall@5` 不下降超过 0.01，P95 增量 ≤ 100ms，降级路径 0 次越界（scope 不扩大）。
- **G4 Rewrite**：条件保持集损伤 = 0（实体/日期/金额/否定/约束），多轮子集 `nDCG@5` 不低于原 query；无增益时保留“可选、默认关闭”。
- **成本**：本阶段外部模型调用 = 0，成本 = 0 元；LIVE rerank/rewrite 需 D-07 预算，本阶段不启用。

Holdout 使用规则：只对**预登记最终候选**跑一次；不据 Holdout 结果回调阈值。若最终候选不达门，默认保持 dense（并保留增强为可配置关闭）。

## 2. 结构切分契约（S3-AC-01）

### 2.1 Chunk 字段（增量）

| 字段 | 语义 | 缺失时 |
|---|---|---|
| `heading`（复用列） | `headingPath`：从文档标题到当前小节的完整路径，` > ` 连接 | 无标题时为 null |
| `char_start` / `char_end` | 该 chunk 在抽取后原文中的字符区间 `[start, end)`（左闭右开） | 历史 chunk 为 null，按 legacy 窗口公式回退 |
| `content_hash` | `sha256(content)` | 历史 chunk 为 null |
| `page_number` | 1 起页码；只有能确定页面归属时写入 | 纯文本/无页信息时为 null，**不编造** |

兼容：字段全部可空、`ddl-auto` 增量加列；旧 chunk 行保持 null，检索/评测按 legacy 公式回退，行为不变。重切分产生新版本行，旧版本 chunk 行与 Citation 不被删除。

### 2.2 切分规则（`structural`）

1. 以 Markdown 标题行（`^#{1,6}\s`）为小节边界；小节 = 标题行 + 其后到下一个标题前的正文。
2. 小节超过 `MAX_CHARS=800` 时按空行/列表项边界拆分为续块，续块不重复标题文本，但 `heading` 仍写完整路径；块间不重叠（结构边界已由标题承担）。
3. 表格块（连续 `|` 行）不得从中间拆开；表格超过 `MAX_CHARS` 时按行拆，续块**重复表头行**（保表头）。
4. 列表按项边界拆分，不拆开单项。
5. 每个 chunk 写入精确 `charStart/charEnd` 与 `contentHash`；`charStart/End` 取自原文偏移，保证与原文逐字一致。
6. 页码：抽取层提供“页区间 → 页码”映射时按 chunk 起点落页；无映射时 null。

`legacy`（默认保持，见 §5）仍为 500 字窗口、100 字重叠。

### 2.3 评测映射

`ChunkEvidenceMatcher` 增加区间入口：chunk 有 `charStart/End` 时直接用该区间与证据行区间求重叠率（阈值仍 0.5），否则回退 legacy 公式。命中仍以“是否覆盖证据原文”判定，不看分数。

## 3. 双路与融合（S3-AC-02）

- `dense`：现有 VectorStore 检索 + DB 复核（`isCurrentChunk`），保留原始向量分；DB 回落只标 `database/lexical`。
- `bm25`：`Bm25Retriever` 对同一空间 active chunk 现算；返回 `bm25Score`。
- `hybrid`：两路各自 top-20 → RRF 融合 → 输出 top-K；响应同时给出 `denseScore/bm25Score/rrfRank`，缺失为 null。
- 分数语义不变：任何一路的分数都不能解释为答案概率；`confidenceBasis` 保持 `retrieval-score-not-probability`。

候选过滤（冻结）：两路都必须过 `isCurrentChunk`（启用 + 文档活动指针 + 唯一 active + 版本 INDEXED + 空间一致）。任何一路失败只降级该路（dense 失败→DB 词项回落；bm25 失败→仅 dense），不扩大 scope。

## 4. Rerank 与 Rewrite（S3-AC-03 / S3-AC-04）

### 4.1 Rerank

- 接口 `Reranker`：`score(query, candidates)`，返回每候选分与模型标识。
- 本阶段唯一启用实现：**本地确定性重排器**（`local-lexical-v1`：字段级词项覆盖 + 标题路径命中 + 分段长度惩罚，权重冻结在实现常量中）。它是“获准模型轨迹”的本地实现，**不是**训练型 Cross-Encoder；语义型 Cross-Encoder 需 D-07 预算，本阶段记 N/A 并写入限制。
- 有界：候选 ≤ 20、输出 8、deadline 200ms（超时/异常/空结果 → 回退融合顺序，记录 `fallbackReason`），不扩大 scope；每候选写入 `rerankScore`、耗时与模型标识。

### 4.2 Rewrite

- 输入：当前问题 + 该会话最近 1 条用户消息（已通过 conversation 归属校验的 history，不读他人会话）。
- 触发：仅追问标记（`那/那么/这个/该/它/还有/如果/呢` 开头或结尾）且存在上一条用户消息。
- 输出：`originalQuery`、`rewrittenQuery`、`historyScope`（conversationId + 上位 messageId）、`version=rule-v1`、`applied`。
- 条件保持：抽取数字/时间/金额/百分号/政策编号/否定词（不、无、未、非、不得、除外）；改写结果必须**包含**原 query 的全部条件项，且不新增否定项；否则回退原 query 并记 `fallbackReason=condition-damage`。
- 失败（历史为空、解析异常、越权历史）→ 原 query；改写只影响检索 query，Prompt 仍用原问题 + 历史。

## 5. 默认值与可回退

| 配置 | 默认 | 说明 |
|---|---|---|
| `agent.kb.chunking` | `legacy` | S3-C 若 G1 通过再切 `structural`；切换只影响新上传版本 |
| `agent.kb.retrieval.mode` | `dense` | 可选 `bm25` / `hybrid`；S3-C 按 G2 决定 |
| `agent.kb.retrieval.rerank` | `off` | 可选 `local`；按 G3 决定 |
| `agent.kb.rewrite.enabled` | `false` | 按 G4 决定是否默认开 |

> S3-C 执行结论（2026-12-27，[CP-044](../../../ledger.md#cp-044)）：G2 通过、G1/G3 未达门、G4 无增益；
> 预登记候选（legacy + hybrid）在 Holdout 上通过全部预登记判据，`agent.kb.retrieval.mode` 默认已切为 `hybrid`；
> 其余默认不变（`chunking=legacy`、`rerank=off`、`rewrite.enabled=false`）。证据见
> [retrieval-ablation-report.md](../../../eval/retrieval-ablation-report.md) 与
> [retrieval-final-holdout-report.md](../../../eval/retrieval-final-holdout-report.md)。

回退：任何模式都可配置回 `dense`；检索策略切换不改 DB 事实与活动指针；评测入口可显式指定模式，不受默认值影响。

## 6. HTTP 兼容（新增，不破坏旧调用）

- `GET /api/kb/spaces/{id}/search` 新增可选 `mode`（`dense|bm25|hybrid`）与 `rerank`（`off|local`）；缺省用配置默认值。
- 响应每条命中新增可选字段：`bm25Score`、`rrfRank`、`rerankScore`、`strategy`；原有 `score/scoreSource/vectorScore/lexicalScore` 保留。
- `/ask` 新增可选 `rewrittenQuery`（仅当 rewrite 生效）与 `rewriteVersion`；不改 `confidenceBasis` 语义。

## 7. 迁移与恢复

- 只做**可空列扩展**（`char_start/char_end/content_hash`），不迁库、不改主键；旧行保持 null 并回退。
- 结构切分只对新上传版本生效；已存在版本不重切。若后续需要全量重切，按 [migration](../../../migration.md) 影子构建 + qrels 映射核验，另行授权。
- 失败回退：新版本入库失败仍按 S2 语义保持旧活动版本；BM25/rerank/rewrite 任一失败只降级该步。

## 8. 证据计划（每项都需真实输入/期望/结果/反例）

| 断言 | 证据 |
|---|---|
| S3-AC-01 | 结构样例单测（标题/列表/表格/超长/分页）、原文区间与 hash 对照、重切分后旧引用可解析 |
| S3-AC-02 | RRF 手算单测、重复 chunk/tie 用例、真实 MySQL+Qdrant 上 dense/bm25 候选与分数 |
| S3-AC-03 | 超时/空/异常降级用例、每候选 rerank 分与耗时、scope 不变 |
| S3-AC-04 | 多轮/near-miss 条件 diff、越权/失败回原 query |
| S3-AC-05 | Dev 逐题轨迹：dense、bm25、hybrid、+rerank、+rewrite、F 组（legacy vs structural） |
| S3-AC-06 | 冻结 manifest + Holdout 终评 + 采用/关闭决定 |
