# S3-A 报告：D-04 冻结、结构切分与词项通道

对应 [CP-037](../../ledger.md#cp-037) / [CP-038](../../ledger.md#cp-038)。实时成绩只写 [ledger](../../ledger.md)，本报告是行为证据入口。

## 1. 范围与设计

按 [retrieval-pipeline-v2.md](../../stages/s3-retrieval/design/retrieval-pipeline-v2.md) 冻结 D-04：BM25 采用**进程内实现（DB active chunk 为数据源）**，RRF `k=60`，rerank 候选 20/输出 8/deadline 200ms，rewrite 只处理追问且条件保持；默认值保持 `chunking=legacy`、`mode=dense`、`rerank=off`、`rewrite=off`，全部可配置回退。

本批交付：

| 文件 | 职责 |
|---|---|
| `com.kbqa.kb.retrieval.ChunkingStrategy` / `ChunkDraft` / `PageSpan` | 切分契约：内容 + 原文区间 + 标题路径 + 页 + 内容 hash |
| `LegacyWindowChunker` | 旧行为（500/100），默认策略，保证 S1 基线可复跑 |
| `StructuralChunker` | 按 Markdown 小节切分；表格/列表不拆断；超长按空行/行边界拆；页信息缺失为 null |
| `ChunkingConfig` | `agent.kb.chunking=legacy|structural`，未知值启动失败 |
| `Bm25Scorer` / `Bm25Retriever` | 进程内 BM25（k1=1.2、b=0.75）+ 空间级 active chunk 候选；超 1 万 chunk 关闭通道 |
| `ChunkEligibility` | S2 冻结的最终上下文资格，dense/bm25 共用 |
| `Chunk.charStart/charEnd/contentHash`（可空列） | 原文定位与 hash；历史行为 null 时按 legacy 公式回退 |
| `ExtractedText` + PDF 页区间 | PDF 按页保留页边界；页未知不编造 |
| `KnowledgeBaseService.retrieve(…, mode)` / Controller `mode` | `dense|bm25` 可配置；bm25 不可用时只降级 dense |
| `RetrievedChunk` 增量字段 | `bm25Score`、`rrfRank`、`rerankScore` 分列，缺失为 null |

## 2. 实际执行与结果

环境：Windows 11、JDK 21、Maven wrapper 3.9.16、H2 内存库 + memory 词法向量库（本批无真实 MySQL/Qdrant，见 §4）。

| 命令 | 结果 |
|---|---|
| `mvnw -B test -Dtest=StructuralChunkerTest,Bm25ScorerTest,Bm25RetrieverTest,KnowledgeBaseServiceTest,KbQaServiceTest,ProtocolBaselineRunTest` | 43 项，0 失败 0 错误（`ProtocolBaselineRunTest` 1 项，S1 基线指标保持不变） |
| `mvnw -B test -Dtest=S3StructuralMappingTest` | 2 项通过：结构 chunk 逐块与原文区间一致、内容 hash 可复算、73 条冻结证据全部可定位；bm25 通道只返回活动版本且带 `bm25Score` |
| `mvnw -B test`（全量回归） | **338 项，0 失败 0 错误，12 条件跳过**（`SemanticCacheQdrantTest` 7 + probe 5，与 S2 相同条件跳过；`S2RealComponentsIT`/`S3RealComponentsIT` 类级跳过不计通过） |

结构切分在冻结语料上的实际产物（9 个 `data/corpus` 文档）：**64 个 chunk，全部带标题路径，最长块 165 字**；表格块含表头与全部数据行（`StructuralChunkerTest.tableIsKeptWholeWithHeaderAndAllRows`）。

## 3. 反例与失败保留

- 首轮 `StructuralChunkerTest` 6 项失败：其中 4 项是实现缺陷（跨小节把过短尾块并入上一块，导致标题路径丢失）——已改为“只在同一小节内合并”，并保留该用例；另 2 项是测试期望写错（legacy 第二块结束位置应为 900；字母数字连续串 `72h` 不拆开），按设计口径修正测试，不是改产品迎合测试。
- 首轮 `KnowledgeBaseServiceTest` 因 `prepare` 重载产生 Mockito 歧义（String / ExtractedText），改为显式 `any(ExtractedText.class)`，未改产品语义。

## 4. 限制与未覆盖（不记通过）

1. 本批无真实 MySQL/Qdrant 证据：`S3-AC-02` 的“真实索引集成”留给 S3-C 的 `S3RealComponentsIT`（隔离容器），本批只记算法/映射与 H2 链路证据，不把 S3-AC-02 记 PASS。
2. memory 向量库是词法余弦，不是真实 embedding；dense 数字只代表当前环境，不能外推语义质量。
3. 结构切分默认仍为 `legacy`：是否切换由 S3-C 的 G1 门决定，本批不改默认值。
4. PDF 页映射在代码层实现，但本轮没有真实多页 PDF 样本做端到端断言；纯文本/无页信息路径为 null，不编造页码。
5. `ProtocolBaselineRunTest` 仍会重写 `eval/baseline-s1-metrics-*`（S2 遗留副作用）；本轮已在测试后恢复这些 S1 证据再提交，未把 S3 代码哈希写进 S1 基线。
