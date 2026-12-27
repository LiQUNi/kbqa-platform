# S3-B 报告：RRF 融合、有界重排与条件保持改写

对应 [CP-040](../../ledger.md#cp-040) / [CP-041](../../ledger.md#cp-041)。实时成绩只写 [ledger](../../ledger.md)，本报告是行为证据入口。设计冻结见 [retrieval-pipeline-v2.md](../../stages/s3-retrieval/design/retrieval-pipeline-v2.md)（D-04，S3-A 冻结，本批不按结果改门）。

## 1. 范围与交付

本批按冻结设计实现 S3-B 四项能力，**默认值全部保持关闭**（`mode=dense`、`rerank=off`、`rewrite.enabled=false`），保证既有行为与 S1 基线不变；是否切换由 S3-C 的 G1–G4 门决定。

| 文件 | 职责 |
|---|---|
| `retrieval/RrfFusion` | RRF `k=60`、rank 从 1；同 chunk 只计首次（最佳）名次；tie-break `denseRank → bm25Rank → chunkId` |
| `retrieval/Reranker` | 重排契约：`score(query, candidates)`，返回候选分、模型标识、耗时与 `fallbackReason` |
| `retrieval/LocalLexicalReranker` | 唯一启用实现 `local-lexical-v1`：候选 ≤20、输出 ≤8、deadline 200ms；标题 0.25 + 正文 0.70 − 长度惩罚 0.05（常量冻结） |
| `retrieval/QueryRewriter` | `rule-v1`：仅追问触发、最多引用上一条用户消息、条件保持（数字/时间/金额/百分号/政策编号 + 否定不新增），失败回原 query |
| `KnowledgeBaseService` | `retrieve(space, query, topK, mode, rerank)`：hybrid = dense20 + bm2520 → RRF；重排只对已过资格门的候选重排/截断；任一路失败只降级该路 |
| `KnowledgeBaseController` | `/search` 的 `rerank` 参数实际生效；`strategy` 反映 `hybrid`/`+rerank` |
| `KbQaService` / `KbQaController` | 改写只替换检索 query，Prompt 仍用原问题 + 历史；`/ask` 仅在生效时返回 `rewrittenQuery`/`rewriteVersion` |

## 2. 实际执行与结果

环境：Windows 11、JDK 21、Maven wrapper 3.9.16、H2 内存库 + memory 词法向量库（本批仍无真实 MySQL/Qdrant，见 §4）。

| 命令 | 结果 |
|---|---|
| `mvnw -B test -Dtest=RrfFusionTest,LocalLexicalRerankerTest,QueryRewriterTest,KnowledgeBaseServiceTest,KbQaServiceTest` | **52 项，0 失败 0 错误**（RRF 4、重排 6、改写 8、KB 服务 14、QA 服务 20） |
| `mvnw -B test -Dtest=ProtocolBaselineRunTest,S3StructuralMappingTest` | 3 项通过：S1 同协议基线仍可复跑、结构切分映射不受本批影响 |
| `mvnw -B test`（全量回归） | **365 项，0 失败 0 错误，12 条件跳过**（`SemanticCacheQdrantTest` 7 + probe 5，与 S2/S3-A 相同；真实组件 IT 类级跳过不计通过） |

### 2.1 本批新增断言（对应 spec 最低证据）

| 断言 | 证据（测试） | 关键结果 |
|---|---|---|
| RRF 手算 | `RrfFusionTest.handComputedScoresRanksAndOrder` | dense `[a,b]` + bm25 `[b,c]` → `b=1/62+1/61`、`a=1/61`、`c=1/62`，顺序 `b,a,c`；`b` 同带 `vectorScore=0.8` 与 `bm25Score=3.2` |
| 重复 chunk 只计首次 | `RrfFusionTest.duplicateChunkCountsFirstRankOnly` | dense `[a,a,b]`：`a` 只按 rank 1 计一次，`b` 按列表位置 rank 3 |
| tie | `RrfFusionTest.equalScoresPreferSmallerDenseRank` | `y(dense2+bm253)` 与 `x(dense3+bm252)` 同分时，denseRank 小者先 |
| Hybrid 生效 | `KnowledgeBaseServiceTest.hybridFusesDenseAndBm25WithRrfRanks` | `source=hybrid`、`rrfRank=1..3`，两路分列不混淆 |
| 单路失败降级 | `hybridDegradesToDenseWhenBm25Unavailable`、`bm25ModeDegradesToDenseWhenUnavailable` | BM25 不可用 → 只用 dense 候选（`source=vector`），不假装融合 |
| 重排有界 | `LocalLexicalRerankerTest.capsCandidatesAndOutput` | 25 个候选 → 打分 20、输出 8；模型标识 `local-lexical-v1` |
| 重排超时 | `deadlineExceededFallsBackToInputOrderWithoutScores` | `fallbackReason=deadline-*`，回原顺序、无 `rerankScore` |
| 重排异常 | `exceptionFallsBackToInputOrder` | `fallbackReason=exception-*`，回原顺序 |
| 重排空结果 | `nonFiniteScoreFallsBackAsEmptyResult` | `fallbackReason=empty-result` |
| 重排不扩 scope | `KnowledgeBaseServiceTest.rerankCannotAddChunksOutsideCandidates` | 重排器返回候选外 chunk 被过滤，最终只含原候选 |
| 重排实际生效 | `rerankLocalReordersAndMarksScore` | dense 顺序 `weak,strong` → 重排后 top-1 为文本覆盖更高的 `strong`，`primaryScore=rerankScore` |
| 改写多轮 | `QueryRewriterTest.rewritesFollowUpWithPreviousUserMessage` | 追问 + 上一条用户消息 → `applied=true`、`version=rule-v1`、带 `conversationId/previousMessageId` |
| 改写不触发 | `doesNotRewriteWithoutFollowUpMarker`、`doesNotRewriteWithoutHistory`、`disabledNeverRewrites` | 分别回 `no-follow-up-marker`/`no-history`/`disabled` |
| 条件损伤反例 | `previousMessageAddingNegationIsConditionDamage` | 上一条含“未” → 新增否定 → `condition-damage`，回原 query |
| 否定不误伤 | `sameNegationInBothTurnsIsNotDamage` | 两轮同一否定 → 不算损伤，正常改写 |
| 条件抽取 | `conditionsCoverNumbersTimesAmountsPercentAndPolicyNumbers` | 抽出 `P-2024`、`2024-01-01`、`72 小时`、`100 元`、`30%`、`15 天`，重叠片段不重复计 |
| 改写接线 | `KbQaServiceTest.rewriteUsesPreviousUserMessageForRetrievalOnly` | 检索用 `previous\nquestion`，Prompt 不含拼接串（仍用原问题 + 历史）；`/ask` 返回 `rewrittenQuery/rewriteVersion` |
| 越权历史不进改写 | `KbQaServiceTest.foreignConversationRejectedBeforeRewriteAndRetrieval` | 他人会话先 403，改写器零交互、检索零调用 |

## 3. 反例与失败保留（未隐藏）

- 首轮 `KnowledgeBaseServiceTest` 5 项报 `UnfinishedStubbingException`：测试在 `thenReturn(...)` 参数里再次 `when(...)` 构造 mock 向量命中。改为先构造命中对象再 stub，**未改产品代码**。
- 首轮 `RrfFusionTest.handComputedScoresRanksAndOrder` 1 项失败：测试把 `b` 的 `denseRank` 写成 1，实际 dense 列表 `[a,b]` 中 `b` 是 rank 2（分数公式随之仍是 `1/62+1/61`）。按设计口径修正测试期望，不是改算法迎合测试。
- 首轮 `ProtocolBaselineRunTest` 上下文加载失败：`KnowledgeBaseService` 构造器新增 `Reranker`，而该 `@DataJpaTest` 切片按类显式 `@Import`。把 `LocalLexicalReranker` 加入该测试的 `@Import` 后通过；产品语义不变。
- `ProtocolBaselineRunTest` 运行会重写 `eval/baseline-s1-metrics-*`（S2 遗留副作用）：本轮比对确认**质量指标完全一致**，仅生成时间与 Holdout P95 抖动（4→3ms）变化，已 `git checkout` 恢复为 HEAD 版本后再提交。

## 4. 限制与未覆盖（不记通过）

1. **S3-AC-02 仍为部分覆盖**：本批有 RRF 手算与 H2 双路证据；真实 MySQL 8.4 + Qdrant 上的 dense/bm25 候选与分数留给 S3-C 的 `S3RealComponentsIT`。
2. **S3-AC-03 仍为部分覆盖**：降级/有界/每候选分/scope 不变均有测试；"获准模型轨迹"本阶段以本地确定性实现 `local-lexical-v1` 代替，语义型 Cross-Encoder 需 D-07 预算，记 N/A 并写入限制。
3. **S3-AC-04 仍为部分覆盖**：规则改写与条件 diff 已测；`rule-v1` 是字面包含判定，不做同义/指代消解，条件项按字面包含校验（已在类注释与本节注明）。
4. **S3-AC-05 未开始**：Dev 消融、逐题轨迹与 F 组对照属 S3-C；本批只保证各策略可通过参数独立执行。
5. 无真实 embedding：memory 向量库是词法余弦，dense 数字不代表语义质量，不能外推。
6. 默认值未改：`chunking=legacy`、`mode=dense`、`rerank=off`、`rewrite.enabled=false`，未达 G1–G4 门之前不改产品默认。
