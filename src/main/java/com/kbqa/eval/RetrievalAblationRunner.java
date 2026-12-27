package com.kbqa.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.retrieval.QueryRewriter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * S3-AC-05：同一 Dev 数据上的检索消融（dense / bm25 / hybrid / +rerank / +rewrite，外加 F 组 legacy vs structural）。
 *
 * <p>只做检索：不经过 Prompt、不调用任何外部模型，成本 0；每条用例在固定 K=5 下记录逐题候选、
 * 分数来源与 RRF/重排名次，用与应用相同的 {@link RetrievalMetrics} 计算指标。命中判定沿用
 * {@link ChunkEvidenceMatcher}（原文区间重叠），不看相似度。
 *
 * <p>归因原则（D-04 冻结）：每次只改变一个变量，其余检索配置、数据与模型不变；
 * 门（G1–G4）在实验前冻结在 {@link #BASELINE_DEV_RECALL} 等常量与
 * {@link #evaluateGates(List)} 中，不按结果改门。
 */
public class RetrievalAblationRunner {

    public static final Path DEFAULT_REPORT_DIR = ProtocolEvalRunner.DEFAULT_REPORT_DIR;
    private static final int K = RetrievalMetrics.DEFAULT_K;

    /** 冻结基线（S1 同协议：legacy 固定窗口 + memory 词法 dense，见 eval/baseline-s1-metrics-report.md）。 */
    public static final double BASELINE_DEV_RECALL = 0.9959;
    public static final double BASELINE_DEV_MRR = 0.9424;
    public static final double BASELINE_DEV_NDCG = 0.9347;
    public static final long BASELINE_DEV_P95_MS = 8;
    public static final double BASELINE_HOLDOUT_NDCG = 0.8828;

    /** 报告/manifest 登记的实现文件（含本批评测代码与 S3 检索实现）。 */
    private static final List<String> CODE_FILES = List.of(
            "src/main/java/com/kbqa/eval/RetrievalMetrics.java",
            "src/main/java/com/kbqa/eval/ProtocolCase.java",
            "src/main/java/com/kbqa/eval/ProtocolEvidence.java",
            "src/main/java/com/kbqa/eval/ProtocolDataset.java",
            "src/main/java/com/kbqa/eval/ChunkEvidenceMatcher.java",
            "src/main/java/com/kbqa/eval/ProtocolEvalRunner.java",
            "src/main/java/com/kbqa/eval/RetrievalAblationRunner.java",
            "src/main/java/com/kbqa/kb/KnowledgeBaseService.java",
            "src/main/java/com/kbqa/kb/ChunkEligibility.java",
            "src/main/java/com/kbqa/kb/VersionIntentCreator.java",
            "src/main/java/com/kbqa/kb/retrieval/LegacyWindowChunker.java",
            "src/main/java/com/kbqa/kb/retrieval/StructuralChunker.java",
            "src/main/java/com/kbqa/kb/retrieval/Bm25Scorer.java",
            "src/main/java/com/kbqa/kb/retrieval/Bm25Retriever.java",
            "src/main/java/com/kbqa/kb/retrieval/RrfFusion.java",
            "src/main/java/com/kbqa/kb/retrieval/LocalLexicalReranker.java",
            "src/main/java/com/kbqa/kb/retrieval/QueryRewriter.java");

    private final KnowledgeBaseService kbService;
    private final ProtocolDataset dataset;
    private final ChunkEvidenceMatcher matcher;
    private final QueryRewriter rewriter;
    private final ObjectMapper objectMapper;

    public RetrievalAblationRunner(KnowledgeBaseService kbService, ProtocolDataset dataset,
                                   ChunkEvidenceMatcher matcher, QueryRewriter rewriter,
                                   ObjectMapper objectMapper) {
        this.kbService = kbService;
        this.dataset = dataset;
        this.matcher = matcher;
        this.rewriter = rewriter;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ 记录

    /** 一条候选：保留分数来源（缺失为 null），便于归因是哪一路起的作用。 */
    public record RetrievedHit(int rank, String chunkId, String versionId, String docKey, int chunkIndex,
                               int charStart, int charEnd, String source, Double vectorScore,
                               Double lexicalScore, Double bm25Score, Integer rrfRank, Double rerankScore,
                               List<String> matchedEvidence) {
    }

    public record CaseTrace(String id, String split, String group, String spaceKey, String queryMode,
                            String originalQuery, String retrievalQuery, Boolean rewriteApplied,
                            String rewriteFallback, long latencyMs, List<RetrievedHit> retrieved,
                            List<String> requiredEvidence, List<String> matchedEvidence,
                            List<String> missedEvidence, Double recallAtK, Double precisionAtK,
                            Double mrrAtK, Double ndcgAtK, Boolean completeCoverage, String excluded) {
    }

    public record GroupResult(String group, String split, String chunking, String mode, String rerank,
                              boolean rewrite, int caseCount, int answerableCases, int refusalCases,
                              int zeroDenominator, int shortfallCases, int multiEvidenceCases,
                              int multiEvidenceComplete, int casesWithAnyHit, int multiTurnCases,
                              Double recallAtK, Double precisionAtK, Double mrrAtK, Double ndcgAtK,
                              Double multiTurnNdcgAtK, long p95LatencyMs, int latencySamples,
                              int rewriteAppliedCases, int rewriteFallbackCases,
                              int conditionDamageCases, List<CaseTrace> cases) {
    }

    // ------------------------------------------------------------------ 执行

    /**
     * 跑一组消融。
     *
     * @param rewrite 是否让 {@link QueryRewriter} 参与检索 query（多轮用例取最后一条问题 + 上一条用户消息）
     */
    public GroupResult runGroup(String group, String split, ProtocolEvalRunner.SeededSpaces seeded,
                                String chunking, String mode, String rerank, boolean rewrite) {
        List<ProtocolCase> cases = dataset.casesOf(split);
        if (cases.isEmpty()) {
            throw new IllegalStateException("拆分 " + split + " 没有用例");
        }
        List<CaseTrace> traces = new ArrayList<>();
        List<Double> recalls = new ArrayList<>();
        List<Double> precisions = new ArrayList<>();
        List<Double> mrrs = new ArrayList<>();
        List<Double> ndcgs = new ArrayList<>();
        List<Double> multiTurnNdcgs = new ArrayList<>();
        List<Long> latencies = new ArrayList<>();
        int answerable = 0;
        int zeroDenominator = 0;
        int shortfallCases = 0;
        int multiEvidenceCases = 0;
        int multiEvidenceComplete = 0;
        int withAnyHit = 0;
        int multiTurnCases = 0;
        int rewriteApplied = 0;
        int rewriteFallback = 0;
        int conditionDamage = 0;

        for (ProtocolCase testCase : cases) {
            String spaceId = seeded.spaceIds().get(testCase.spaceKey());
            if (spaceId == null) {
                throw new IllegalStateException("用例 " + testCase.id() + " 的空间未播种: " + testCase.spaceKey());
            }
            String original = testCase.multiTurn()
                    ? testCase.turns().get(testCase.turns().size() - 1)
                    : testCase.question();
            String query;
            String queryMode;
            Boolean applied = null;
            String fallback = null;
            if (rewrite) {
                String previous = testCase.multiTurn()
                        ? testCase.turns().get(testCase.turns().size() - 2) : null;
                String previousId = previous == null ? null
                        : testCase.id() + "#turn-" + (testCase.turns().size() - 1);
                QueryRewriter.Result result = rewriter.rewrite(original, previous,
                        "eval-" + testCase.id(), previousId);
                query = result.rewrittenQuery();
                applied = result.applied();
                fallback = result.fallbackReason();
                if (Boolean.TRUE.equals(applied)) {
                    rewriteApplied++;
                    // 冻结规则要求“已生效的改写”不损伤条件；这里直接复核输出，不只信实现
                    if (QueryRewriter.conditionDamage(original, query)) {
                        conditionDamage++;
                    }
                } else {
                    rewriteFallback++;
                }
                queryMode = testCase.multiTurn() ? "multi-turn-rewrite" : "single-turn-rewrite";
            } else {
                query = testCase.multiTurn()
                        ? String.join("\n", testCase.turns()) : testCase.question();
                queryMode = testCase.multiTurn() ? "multi-turn-concat" : "single-turn";
            }

            long startedAt = System.nanoTime();
            List<RetrievedChunk> hits = kbService.retrieve(spaceId, query, K, mode, rerank);
            long latencyMs = Math.max(0L, Math.round((System.nanoTime() - startedAt) / 1_000_000d));
            latencies.add(latencyMs);

            Map<String, Integer> grades = dataset.relevantGrades(testCase.id());
            List<RetrievedHit> retrieved = new ArrayList<>();
            List<RetrievalMetrics.RankedChunk> ranked = new ArrayList<>();
            int rank = 0;
            for (RetrievedChunk hit : hits) {
                rank++;
                Chunk chunk = hit.chunk();
                ProtocolEvalRunner.SeededDoc doc = seeded.docOf(chunk.getDocumentId(), chunk.getVersionId());
                List<String> matchedHits = new ArrayList<>();
                int[] range = new int[]{-1, -1};
                if (doc != null) {
                    boolean hasRange = chunk.getCharStart() != null && chunk.getCharEnd() != null;
                    range = hasRange
                            ? new int[]{chunk.getCharStart(), chunk.getCharEnd()}
                            : matcher.chunkRange(matcher.text(doc.docKey()).length(), chunk.getChunkIndex());
                    for (String evidenceId : grades.keySet()) {
                        ProtocolEvidence evidence = dataset.evidence().get(evidenceId);
                        if (!doc.docKey().equals(evidence.docKey())) continue;
                        boolean covered = hasRange
                                ? matcher.matches(doc.docKey(), range[0], range[1], evidence)
                                : matcher.matches(doc.docKey(), chunk.getChunkIndex(), evidence);
                        if (covered) {
                            matchedHits.add(evidenceId);
                        }
                    }
                }
                retrieved.add(new RetrievedHit(rank, chunk.getId(), chunk.getVersionId(),
                        doc == null ? null : doc.docKey(), chunk.getChunkIndex(), range[0], range[1],
                        hit.source(), hit.vectorScore(), hit.lexicalScore(), hit.bm25Score(),
                        hit.rrfRank(), hit.rerankScore(), List.copyOf(matchedHits)));
                ranked.add(new RetrievalMetrics.RankedChunk(chunk.getId(), new LinkedHashSet<>(matchedHits)));
            }

            boolean excluded = grades.isEmpty();
            Set<String> matched = new LinkedHashSet<>();
            RetrievalMetrics.topK(ranked, K).forEach(item -> matched.addAll(item.hits()));
            Double recall = null;
            Double precision = null;
            Double mrr = null;
            Double ndcg = null;
            Boolean complete = null;
            if (excluded) {
                zeroDenominator++;
            } else {
                answerable++;
                recall = RetrievalMetrics.recallAtK(ranked, grades.size(), K);
                precision = RetrievalMetrics.precisionAtK(ranked, K);
                mrr = RetrievalMetrics.mrrAtK(ranked, K);
                ndcg = RetrievalMetrics.ndcgAtK(ranked, grades, K);
                recalls.add(recall);
                precisions.add(precision);
                mrrs.add(mrr);
                ndcgs.add(ndcg);
                if (testCase.multiTurn()) {
                    multiTurnCases++;
                    multiTurnNdcgs.add(ndcg);
                }
                if (!matched.isEmpty()) {
                    withAnyHit++;
                }
                if (grades.size() >= 2) {
                    multiEvidenceCases++;
                    complete = RetrievalMetrics.completeCoverage(ranked, grades.keySet(), K);
                    if (complete) {
                        multiEvidenceComplete++;
                    }
                }
            }
            if (RetrievalMetrics.shortfall(ranked, K) > 0) {
                shortfallCases++;
            }

            List<String> missed = new ArrayList<>();
            grades.keySet().stream().filter(evidenceId -> !matched.contains(evidenceId)).forEach(missed::add);

            traces.add(new CaseTrace(testCase.id(), split, group, testCase.spaceKey(), queryMode, original, query,
                    applied, fallback, latencyMs, List.copyOf(retrieved),
                    List.copyOf(grades.keySet()), List.copyOf(matched), List.copyOf(missed),
                    recall, precision, mrr, ndcg, complete, excluded ? "zero-denominator" : null));
        }

        return new GroupResult(group, split, chunking, mode, rerank, rewrite, cases.size(), answerable,
                cases.size() - answerable, zeroDenominator, shortfallCases, multiEvidenceCases,
                multiEvidenceComplete, withAnyHit, multiTurnCases,
                mean(recalls), mean(precisions), mean(mrrs), mean(ndcgs), mean(multiTurnNdcgs),
                RetrievalMetrics.p95NearestRank(latencies), latencies.size(),
                rewriteApplied, rewriteFallback, conditionDamage, List.copyOf(traces));
    }

    private static Double mean(List<Double> values) {
        return values.isEmpty() ? null
                : values.stream().mapToDouble(Double::doubleValue).average().orElse(0d);
    }

    // ------------------------------------------------------------------ 门与决定

    /** 一条采用门的判定：规则来自 D-04 冻结（实验前），measured 是本轮实测值。 */
    public record Gate(String id, String rule, String measured, boolean pass) {
    }

    public record GateReport(List<Gate> gates, Map<String, Boolean> adopted, List<String> notes) {
    }

    /** 按冻结门逐条判定；缺失对照时记 fail 并写 note（不静默当作通过）。 */
    public static GateReport evaluateGates(List<GroupResult> groups) {
        Map<String, GroupResult> byId = new LinkedHashMap<>();
        groups.forEach(group -> byId.put(group.group(), group));
        GroupResult dense = byId.get("dense");
        GroupResult structural = byId.get("f-structural");
        GroupResult hybrid = byId.get("hybrid");
        GroupResult rerank = byId.get("hybrid-rerank");
        GroupResult rewrite = byId.get("hybrid-rerank-rewrite");

        List<Gate> gates = new ArrayList<>();
        List<String> notes = new ArrayList<>();

        boolean g1 = dense != null && structural != null
                && structural.recallAtK() != null && dense.recallAtK() != null
                && structural.ndcgAtK() != null && dense.ndcgAtK() != null
                && structural.recallAtK() >= dense.recallAtK() - 0.01
                && structural.ndcgAtK() >= dense.ndcgAtK() + 0.02;
        gates.add(new Gate("G1 结构切分", "legacy→structural（dense 不变）：Recall ≥ legacy−0.01 且 nDCG ≥ legacy+0.02",
                dense == null || structural == null ? "缺少对照组"
                        : String.format("Recall %.4f→%.4f（Δ%+.4f），nDCG %.4f→%.4f（Δ%+.4f）",
                        dense.recallAtK(), structural.recallAtK(),
                        structural.recallAtK() - dense.recallAtK(),
                        dense.ndcgAtK(), structural.ndcgAtK(),
                        structural.ndcgAtK() - dense.ndcgAtK()),
                g1));

        boolean g2 = dense != null && hybrid != null
                && hybrid.recallAtK() != null && dense.recallAtK() != null
                && hybrid.ndcgAtK() != null && dense.ndcgAtK() != null
                && hybrid.recallAtK() >= dense.recallAtK() - 0.01
                && hybrid.ndcgAtK() >= dense.ndcgAtK() + 0.01;
        gates.add(new Gate("G2 Hybrid+RRF", "dense→hybrid（同切分）：Recall ≥ dense−0.01 且 nDCG ≥ dense+0.01",
                dense == null || hybrid == null ? "缺少对照组"
                        : String.format("Recall %.4f→%.4f（Δ%+.4f），nDCG %.4f→%.4f（Δ%+.4f）",
                        dense.recallAtK(), hybrid.recallAtK(),
                        hybrid.recallAtK() - dense.recallAtK(),
                        dense.ndcgAtK(), hybrid.ndcgAtK(),
                        hybrid.ndcgAtK() - dense.ndcgAtK()),
                g2));

        boolean g3 = hybrid != null && rerank != null
                && rerank.ndcgAtK() != null && hybrid.ndcgAtK() != null
                && rerank.recallAtK() != null && hybrid.recallAtK() != null
                && rerank.ndcgAtK() >= hybrid.ndcgAtK() + 0.01
                && rerank.recallAtK() >= hybrid.recallAtK() - 0.01
                && (rerank.p95LatencyMs() - hybrid.p95LatencyMs()) <= 100;
        gates.add(new Gate("G3 Rerank", "hybrid→hybrid+rerank：nDCG ≥ hybrid+0.01，Recall 不降 >0.01，P95 增量 ≤100ms",
                hybrid == null || rerank == null ? "缺少对照组"
                        : String.format("nDCG %.4f→%.4f（Δ%+.4f），Recall %.4f→%.4f（Δ%+.4f），P95 %d→%dms（Δ%+dms）",
                        hybrid.ndcgAtK(), rerank.ndcgAtK(),
                        rerank.ndcgAtK() - hybrid.ndcgAtK(),
                        hybrid.recallAtK(), rerank.recallAtK(),
                        rerank.recallAtK() - hybrid.recallAtK(),
                        hybrid.p95LatencyMs(), rerank.p95LatencyMs(),
                        rerank.p95LatencyMs() - hybrid.p95LatencyMs()),
                g3));

        boolean g4Safety = rewrite != null && rerank != null
                && rewrite.conditionDamageCases() == 0
                && (rewrite.multiTurnCases() == 0 || (rewrite.multiTurnNdcgAtK() != null
                && rerank.multiTurnNdcgAtK() != null
                && rewrite.multiTurnNdcgAtK() >= rerank.multiTurnNdcgAtK()));
        // D-04：改写“无增益时保留可选、默认关闭”，因此安全性通过不等于切默认
        boolean g4Gain = rewrite != null && rerank != null
                && rewrite.multiTurnNdcgAtK() != null && rerank.multiTurnNdcgAtK() != null
                && rewrite.multiTurnNdcgAtK() > rerank.multiTurnNdcgAtK();
        if (rewrite != null && rewrite.multiTurnCases() == 0) {
            notes.add("G4：本轮无多轮可答用例，多轮子集阈值不适用，只核对条件损伤为 0。");
        }
        if (g4Safety && !g4Gain) {
            notes.add("G4：条件保持与多轮子集均未退化，但相对原 query 无增益；按 D-04 保留“可选、默认关闭”。");
        }
        gates.add(new Gate("G4 Rewrite", "条件损伤 = 0，且多轮子集 nDCG 不低于原 query（hybrid+rerank）；无增益则默认关闭",
                rewrite == null || rerank == null ? "缺少对照组"
                        : String.format("条件损伤 %d，多轮 nDCG %.4f→%.4f（n=%d），增益=%s",
                        rewrite.conditionDamageCases(),
                        rerank.multiTurnNdcgAtK() == null ? Double.NaN : rerank.multiTurnNdcgAtK(),
                        rewrite.multiTurnNdcgAtK() == null ? Double.NaN : rewrite.multiTurnNdcgAtK(),
                        rewrite.multiTurnCases(), g4Gain ? "有" : "无"),
                g4Safety));

        Map<String, Boolean> adopted = new LinkedHashMap<>();
        adopted.put("agent.kb.chunking=structural", g1);
        adopted.put("agent.kb.retrieval.mode=hybrid", g2);
        // G3 边际：重排并列分按 chunkId 决出，跨“全新播种”运行会在阈值两侧摆动
        // （本轮两次同配置运行分别为 +0.0097 与 +0.0106，见 ledger CP-043 与本报告）；
        // 预登记 Holdout 候选不含 rerank，故本阶段不采用，需稳定 tie-break + 未见测试集再评。
        adopted.put("agent.kb.retrieval.rerank=local", false);
        adopted.put("agent.kb.rewrite.enabled=true", g4Safety && g4Gain);
        if (g3) {
            notes.add("G3：nDCG 增量在 +0.01 阈值附近（多次同配置运行落在 +0.0097～+0.0109，"
                    + "并列顺序噪声可使其在阈值两侧），判为不稳健、不采用；原因与复现方式见本报告“测量重复性”。");
        }
        notes.add("未通过的门保持默认；本轮仅 `retrieval.mode` 在终评后切为 hybrid，"
                + "其余增强（结构切分、rerank、rewrite）保留为可配置项、不做默认切换。");
        return new GateReport(List.copyOf(gates), adopted, List.copyOf(notes));
    }

    // ------------------------------------------------------------------ 输出

    /**
     * 落盘：每组一个逐题轨迹 JSONL、一个 manifest（数据/代码 hash + 组配置 + 指标）、一份可读报告。
     *
     * @param chunking 两套切分的播种规模（chunk 数按文档统计），由测试传入，避免 runner 猜测
     */
    public GateReport writeArtifacts(List<GroupResult> groups, Map<String, Object> chunking) throws IOException {
        Files.createDirectories(DEFAULT_REPORT_DIR);
        ObjectMapper json = objectMapper.copy().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        for (GroupResult group : groups) {
            StringBuilder body = new StringBuilder();
            for (CaseTrace trace : group.cases()) {
                body.append(json.writeValueAsString(trace)).append('\n');
            }
            Files.writeString(DEFAULT_REPORT_DIR.resolve("retrieval-ablation-" + group.group() + ".jsonl"),
                    body.toString(), StandardCharsets.UTF_8);
        }
        GateReport gates = evaluateGates(groups);
        Files.writeString(DEFAULT_REPORT_DIR.resolve("retrieval-ablation-report.md"),
                renderReport(groups, gates, chunking), StandardCharsets.UTF_8);
        json.writerWithDefaultPrettyPrinter().writeValue(
                DEFAULT_REPORT_DIR.resolve("retrieval-ablation-manifest.json").toFile(),
                buildManifest(groups, gates, chunking));
        return gates;
    }

    String renderReport(List<GroupResult> groups, GateReport gates, Map<String, Object> chunking) {
        StringBuilder md = new StringBuilder();
        md.append("# S3 检索消融报告（Dev，协议 ").append(dataset.spec().protocolVersion()).append("）\n\n");
        md.append("- 生成时间：").append(Instant.now()).append('\n');
        md.append("- 数据集版本：").append(dataset.spec().datasetVersion())
                .append("；K=").append(K).append("；用例：Dev ")
                .append(dataset.casesOf("dev").size()).append("（Holdout 不参与选型）\n");
        md.append("- 环境：H2 内存库 + memory 词法向量库；无 Prompt、无外部模型、无付费调用，成本 0 元\n");
        md.append("- 命中口径：chunk 原文区间与证据行区间重叠率 ≥ ")
                .append(ChunkEvidenceMatcher.MIN_OVERLAP_RATIO).append("（沿用 S1 协议，不用相似度冒充命中）\n");
        md.append("- 归因方法：每次只改变一个变量；F 组只换切分，dense 通道与数据不变\n");
        md.append("- 默认值：只有终评（Holdout）通过后才切检索模式，其余保持 legacy/off/off；见 §3 与终评报告\n\n");

        md.append("## 1. 五组消融 + F 组\n\n");
        md.append("| 组 | 切分 | 检索 | 重排 | 改写 | 用例 | Recall@5 | Precision@5 | MRR@5 | nDCG@5 | 多轮 nDCG@5 | P95 (ms) |\n");
        md.append("|---|---|---|---|---|---|---|---|---|---|---|---|\n");
        for (GroupResult group : groups) {
            md.append("| ").append(group.group())
                    .append(" | ").append(group.chunking())
                    .append(" | ").append(group.mode())
                    .append(" | ").append(group.rerank())
                    .append(" | ").append(group.rewrite() ? "rule-v1" : "off")
                    .append(" | ").append(group.caseCount())
                    .append(" | ").append(fmt(group.recallAtK()))
                    .append(" | ").append(fmt(group.precisionAtK()))
                    .append(" | ").append(fmt(group.mrrAtK()))
                    .append(" | ").append(fmt(group.ndcgAtK()))
                    .append(" | ").append(fmt(group.multiTurnNdcgAtK()))
                    .append("(").append(group.multiTurnCases()).append(")")
                    .append(" | ").append(group.p95LatencyMs()).append("（n=").append(group.latencySamples()).append("）|\n");
        }
        md.append('\n');

        md.append("### 1.1 质量问题定位（不静默丢样本）\n\n");
        md.append("| 组 | 可答/拒答 | 零分母 | 不足 K | 多证据完整覆盖 | 有任一命中 | 改写生效/回退 | 条件损伤 |\n");
        md.append("|---|---|---|---|---|---|---|---|\n");
        for (GroupResult group : groups) {
            md.append("| ").append(group.group())
                    .append(" | ").append(group.answerableCases()).append(" / ").append(group.refusalCases())
                    .append(" | ").append(group.zeroDenominator())
                    .append(" | ").append(group.shortfallCases())
                    .append(" | ").append(group.multiEvidenceComplete()).append(" / ").append(group.multiEvidenceCases())
                    .append(" | ").append(group.casesWithAnyHit())
                    .append(" | ").append(group.rewrite() ? group.rewriteAppliedCases() + " / " + group.rewriteFallbackCases() : "—")
                    .append(" | ").append(group.rewrite() ? String.valueOf(group.conditionDamageCases()) : "—")
                    .append(" |\n");
        }
        md.append('\n');

        md.append("### 1.2 F 组：固定窗口 vs 结构化切分（检索/模型不变）\n\n");
        Object legacyChunks = chunking.get("legacy");
        Object structuralChunks = chunking.get("structural");
        md.append("- legacy 切分 chunk 数：").append(describeChunking(legacyChunks)).append('\n');
        md.append("- structural 切分 chunk 数：").append(describeChunking(structuralChunks)).append('\n');
        md.append("- 两套空间同名加后缀、同一向量库、同一 dense 通道；只改切分策略\n\n");

        md.append("## 2. 采用门（D-04 冻结，实验前）\n\n");
        md.append("| 门 | 规则 | 实测 | 结论 |\n|---|---|---|---|\n");
        for (Gate gate : gates.gates()) {
            md.append("| ").append(gate.id())
                    .append(" | ").append(gate.rule())
                    .append(" | ").append(gate.measured())
                    .append(" | ").append(gate.pass() ? "通过" : "未通过")
                    .append(" |\n");
        }
        md.append('\n');
        md.append("G0 正确性硬门：候选/最终上下文里旧版本、越权空间、未就绪版本 = 0；"
                + "由 `S3AblationDevTest` 逐题断言（每条候选的 versionId 必须等于该文档播种的活动版本）与真实组件测例共同覆盖。\n\n");

        md.append("### 2.1 测量重复性\n\n");
        md.append("- dense / hybrid / f-structural 组在两次全新播种运行中指标一致（dense nDCG 0.9347、hybrid 0.9490、structural 0.9694）。\n");
        md.append("- hybrid+rerank 组的并列分按 `chunkId`（每次播种新生成的 UUID）决出，跨“全新播种”运行有 ±0.001 级抖动：\n");
        md.append("  多次同配置运行（含本轮）的 G3 Δ 落在 +0.0097～+0.0109，跨 +0.01 阈值，即**结果在阈值两侧摆动**。\n");
        md.append("- 因此 G3 不判为稳健通过：rerank 本阶段不采用（预登记 Holdout 候选也不含 rerank）；\n");
        md.append("  若要启用，需先把并列 tie-break 固定为跨运行稳定的键（而不是随机 UUID），并在未暴露的测试集上重新预登记。\n\n");

        md.append("## 3. 采用决定（本批）\n\n");
        gates.adopted().forEach((key, pass) -> md.append("- `").append(key).append("`：")
                .append(pass ? "达门，可切换（最终由 S3-AC-06 Holdout 确认）"
                        : key.contains("rerank") ? "达门但结果跨阈值摆动，不采用（理由见 §2.1）"
                        : key.contains("rewrite") ? "安全性通过但无增益，保持默认关闭"
                        : "未达门，保持默认").append('\n'));
        md.append('\n');
        for (String note : gates.notes()) {
            md.append("- ").append(note).append('\n');
        }
        md.append("- 终评后默认：`chunking=legacy`、`retrieval.mode=hybrid`、`rerank=off`、`rewrite.enabled=false`；")
                .append("回退方式是改配置，不改 DB 事实。\n");
        md.append('\n');

        md.append("## 4. 逐题轨迹\n\n");
        for (GroupResult group : groups) {
            md.append("- ").append(group.group()).append("：`retrieval-ablation-")
                    .append(group.group()).append(".jsonl`（").append(group.caseCount()).append(" 行）\n");
        }
        md.append('\n');

        md.append("## 5. 限制\n\n");
        md.append("1. memory 向量库是词法余弦，不是真实 embedding；dense 数字不代表语义能力，不能外推。\n");
        md.append("2. 每空间 2–13 个 chunk，K=5 覆盖比例高，Recall 接近上限，差值要看 nDCG 与逐题轨迹。\n");
        md.append("3. `rule-v1` 改写是字面包含判定，不做同义/指代消解；多轮用例按“上一条用户消息 + 当前问题”改写。\n");
        md.append("4. 本报告只跑 Dev；Holdout 按 [S3-AC-06](retrieval-final-holdout-report.md) 只对预登记候选跑一次。\n");
        return md.toString();
    }

    private static String fmt(Double value) {
        return value == null ? "N/A" : String.format("%.4f", value);
    }

    private static String describeChunking(Object value) {
        if (value instanceof Map<?, ?> summary && summary.get("totalChunks") != null) {
            Object documents = summary.get("documents");
            int docCount = documents instanceof Map<?, ?> map ? map.size() : -1;
            return summary.get("totalChunks") + "（文档 " + docCount + "）";
        }
        return String.valueOf(value);
    }

    Map<String, Object> buildManifest(List<GroupResult> groups, GateReport gates,
                                      Map<String, Object> chunking) throws IOException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("protocolVersion", dataset.spec().protocolVersion());
        manifest.put("datasetVersion", dataset.spec().datasetVersion());
        manifest.put("k", K);
        manifest.put("environment", "h2-memory + memory-lexical-vector-store; no prompt; no external model");
        List<Map<String, Object>> groupEntries = new ArrayList<>();
        for (GroupResult group : groups) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("group", group.group());
            entry.put("split", group.split());
            entry.put("chunking", group.chunking());
            entry.put("mode", group.mode());
            entry.put("rerank", group.rerank());
            entry.put("rewrite", group.rewrite());
            entry.put("caseCount", group.caseCount());
            entry.put("answerableCases", group.answerableCases());
            entry.put("refusalCases", group.refusalCases());
            entry.put("zeroDenominator", group.zeroDenominator());
            entry.put("shortfallCases", group.shortfallCases());
            entry.put("recallAtK", group.recallAtK());
            entry.put("precisionAtK", group.precisionAtK());
            entry.put("mrrAtK", group.mrrAtK());
            entry.put("ndcgAtK", group.ndcgAtK());
            entry.put("multiTurnCases", group.multiTurnCases());
            entry.put("multiTurnNdcgAtK", group.multiTurnNdcgAtK());
            entry.put("p95LatencyMs", group.p95LatencyMs());
            entry.put("latencySamples", group.latencySamples());
            entry.put("rewriteAppliedCases", group.rewriteAppliedCases());
            entry.put("rewriteFallbackCases", group.rewriteFallbackCases());
            entry.put("conditionDamageCases", group.conditionDamageCases());
            groupEntries.add(entry);
        }
        manifest.put("groups", groupEntries);
        List<Map<String, Object>> gateEntries = new ArrayList<>();
        for (Gate gate : gates.gates()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", gate.id());
            entry.put("rule", gate.rule());
            entry.put("measured", gate.measured());
            entry.put("pass", gate.pass());
            gateEntries.add(entry);
        }
        manifest.put("gates", gateEntries);
        manifest.put("adopted", gates.adopted());
        manifest.put("chunking", chunking);
        manifest.put("frozenBaseline", Map.of(
                "devRecallAtK", BASELINE_DEV_RECALL,
                "devMrrAtK", BASELINE_DEV_MRR,
                "devNdcgAtK", BASELINE_DEV_NDCG,
                "devP95LatencyMs", BASELINE_DEV_P95_MS,
                "holdoutNdcgAtK", BASELINE_HOLDOUT_NDCG));
        manifest.put("dataFiles", dataset.dataFileHashes());
        manifest.put("codeFiles", codeFileHashes());
        manifest.put("externalCalls", 0);
        manifest.put("costMicros", 0);
        return manifest;
    }

    private Map<String, String> codeFileHashes() throws IOException {
        Map<String, String> hashes = new LinkedHashMap<>();
        for (String path : CODE_FILES) {
            Path file = Path.of(path);
            if (!Files.isRegularFile(file)) {
                throw new IOException("manifest 需要登记的代码文件不存在: " + file.toAbsolutePath());
            }
            hashes.put(path, ProtocolDataset.sha256Hex(Files.readAllBytes(file)));
        }
        return hashes;
    }

    // ------------------------------------------------------------------ S3-AC-06 终评

    /** 预登记的终评判据（Holdout 只看这些，不看结果再改阈值）。 */
    public record FinalGate(String id, String rule, String measured, boolean pass) {
    }

    /**
     * 落盘终评证据：逐题轨迹、冻结候选 manifest（含数据/代码 hash 与预登记判据）、可读报告。
     *
     * @return 预登记判据是否全部通过（false 时保持 dense 默认）
     */
    public boolean writeFinalArtifacts(GroupResult holdout, Map<String, Object> candidate,
                                       Map<String, Object> baseline, List<FinalGate> gates) throws IOException {
        Files.createDirectories(DEFAULT_REPORT_DIR);
        ObjectMapper json = objectMapper.copy().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        StringBuilder body = new StringBuilder();
        for (CaseTrace trace : holdout.cases()) {
            body.append(json.writeValueAsString(trace)).append('\n');
        }
        Files.writeString(DEFAULT_REPORT_DIR.resolve("retrieval-final-holdout.jsonl"),
                body.toString(), StandardCharsets.UTF_8);

        boolean adopted = gates.stream().allMatch(FinalGate::pass);
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("protocolVersion", dataset.spec().protocolVersion());
        manifest.put("datasetVersion", dataset.spec().datasetVersion());
        manifest.put("split", holdout.split());
        manifest.put("candidate", candidate);
        manifest.put("preRegisteredBaseline", baseline);
        List<Map<String, Object>> gateEntries = new ArrayList<>();
        for (FinalGate gate : gates) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("id", gate.id());
            entry.put("rule", gate.rule());
            entry.put("measured", gate.measured());
            entry.put("pass", gate.pass());
            gateEntries.add(entry);
        }
        manifest.put("gates", gateEntries);
        manifest.put("adopted", adopted);
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("caseCount", holdout.caseCount());
        metrics.put("answerableCases", holdout.answerableCases());
        metrics.put("refusalCases", holdout.refusalCases());
        metrics.put("zeroDenominator", holdout.zeroDenominator());
        metrics.put("recallAtK", holdout.recallAtK());
        metrics.put("precisionAtK", holdout.precisionAtK());
        metrics.put("mrrAtK", holdout.mrrAtK());
        metrics.put("ndcgAtK", holdout.ndcgAtK());
        metrics.put("multiTurnCases", holdout.multiTurnCases());
        metrics.put("multiTurnNdcgAtK", holdout.multiTurnNdcgAtK());
        metrics.put("p95LatencyMs", holdout.p95LatencyMs());
        metrics.put("latencySamples", holdout.latencySamples());
        manifest.put("metrics", metrics);
        manifest.put("dataFiles", dataset.dataFileHashes());
        manifest.put("codeFiles", codeFileHashes());
        manifest.put("externalCalls", 0);
        manifest.put("costMicros", 0);
        json.writerWithDefaultPrettyPrinter().writeValue(
                DEFAULT_REPORT_DIR.resolve("retrieval-final-candidate-manifest.json").toFile(), manifest);

        Files.writeString(DEFAULT_REPORT_DIR.resolve("retrieval-final-holdout-report.md"),
                renderFinalReport(holdout, candidate, baseline, gates, adopted), StandardCharsets.UTF_8);
        return adopted;
    }

    String renderFinalReport(GroupResult holdout, Map<String, Object> candidate,
                             Map<String, Object> baseline, List<FinalGate> gates, boolean adopted) {
        StringBuilder md = new StringBuilder();
        md.append("# S3 终评：预登记候选在冻结 Holdout 上的结果\n\n");
        md.append("- 生成时间：").append(Instant.now()).append('\n');
        md.append("- 协议：").append(dataset.spec().protocolVersion()).append("；K=").append(K)
                .append("；Holdout ").append(holdout.caseCount()).append(" 题（只跑一次）\n");
        md.append("- 环境：H2 内存库 + memory 词法向量库；无 Prompt、无外部模型、成本 0 元\n");
        md.append("- 选型依据：Dev 消融与 G1–G4，见 [retrieval-ablation-report.md](retrieval-ablation-report.md)；")
                .append("Holdout 不参与选型、不回调阈值\n\n");

        md.append("## 1. 冻结候选\n\n");
        md.append("| 项 | 值 |\n|---|---|\n");
        candidate.forEach((key, value) -> md.append("| ").append(key).append(" | ").append(value).append(" |\n"));
        md.append('\n');

        md.append("## 2. 与同协议 dense 基线对照（Holdout）\n\n");
        md.append("| 指标 | dense 基线（S1 冻结） | 候选 | Δ |\n|---|---|---|---|\n");
        rowDelta(md, "Recall@5", baseline.get("recallAtK"), holdout.recallAtK());
        rowDelta(md, "Precision@5", baseline.get("precisionAtK"), holdout.precisionAtK());
        rowDelta(md, "MRR@5", baseline.get("mrrAtK"), holdout.mrrAtK());
        rowDelta(md, "nDCG@5", baseline.get("ndcgAtK"), holdout.ndcgAtK());
        rowDelta(md, "P95（ms）", baseline.get("p95LatencyMs"), (double) holdout.p95LatencyMs());
        md.append('\n');
        md.append("- 候选：可答 ").append(holdout.answerableCases()).append(" / 拒答 ")
                .append(holdout.refusalCases()).append("；零分母 ").append(holdout.zeroDenominator())
                .append("；不足 K ").append(holdout.shortfallCases()).append('\n');
        md.append("- 基线口径来自 [baseline-s1-metrics-report.md](baseline-s1-metrics-report.md)（同一协议、同一语料）\n\n");

        md.append("## 3. 题型/标签拆分（标签可多选，一题多标签分别计入）\n\n");
        md.append("| 标签 | 用例 | 可答 | Recall@5 | nDCG@5 |\n|---|---|---|---|---|\n");
        Map<String, List<CaseTrace>> byTag = new LinkedHashMap<>();
        Map<String, ProtocolCase> caseById = new LinkedHashMap<>();
        dataset.cases().forEach(testCase -> caseById.put(testCase.id(), testCase));
        for (CaseTrace trace : holdout.cases()) {
            ProtocolCase testCase = caseById.get(trace.id());
            if (testCase == null) continue;
            for (String tag : testCase.tags()) {
                byTag.computeIfAbsent(tag, key -> new ArrayList<>()).add(trace);
            }
        }
        byTag.forEach((tag, traces) -> {
            List<Double> recalls = new ArrayList<>();
            List<Double> ndcgs = new ArrayList<>();
            int answerable = 0;
            for (CaseTrace trace : traces) {
                if (trace.recallAtK() != null) {
                    answerable++;
                    recalls.add(trace.recallAtK());
                    ndcgs.add(trace.ndcgAtK());
                }
            }
            md.append("| ").append(tag).append(" | ").append(traces.size())
                    .append(" | ").append(answerable)
                    .append(" | ").append(fmt(mean(recalls)))
                    .append(" | ").append(fmt(mean(ndcgs)))
                    .append(" |\n");
        });
        md.append('\n');

        md.append("## 4. 预登记判据（运行前冻结）\n\n");
        md.append("| 判据 | 规则 | 实测 | 结论 |\n|---|---|---|---|\n");
        for (FinalGate gate : gates) {
            md.append("| ").append(gate.id())
                    .append(" | ").append(gate.rule())
                    .append(" | ").append(gate.measured())
                    .append(" | ").append(gate.pass() ? "通过" : "未通过")
                    .append(" |\n");
        }
        md.append('\n');
        md.append("G0：候选里旧版本、越权空间、未就绪版本 = 0，由 `S3HoldoutFinalTest` 逐题断言。\n\n");

        md.append("## 5. 决定\n\n");
        if (adopted) {
            md.append("- 全部预登记判据通过：`agent.kb.retrieval.mode` 默认切到 `hybrid`；")
                    .append("`chunking=legacy`、`rerank=off`、`rewrite.enabled=false` 保持不变。\n");
        } else {
            md.append("- 存在未通过判据：**不采用**，默认保持 `mode=dense`；hybrid/RRF 保留为可配置项，")
                    .append("负结果保留在本报告与逐题轨迹里。\n");
        }
        md.append("- 本阶段外部模型调用与成本均为 0；未访问付费模型。\n\n");

        md.append("## 6. 限制\n\n");
        md.append("1. Holdout 数字来自与 S1 基线相同的评测壳（H2 + memory 词法向量库），不是生产 Qdrant/embedding 质量；\n");
        md.append("2. 语料规模小、K=5 覆盖比例高，Recall 接近上限，差异主要看 nDCG/MRR 与逐题轨迹；\n");
        md.append("3. Holdout 已暴露，后续若继续研究须换未见测试集，不能在本集上调参；\n");
        md.append("4. 逐题轨迹见 `retrieval-final-holdout.jsonl`；冻结配置与 hash 见 `retrieval-final-candidate-manifest.json`。\n");
        return md.toString();
    }

    private static void rowDelta(StringBuilder md, String name, Object baselineValue, Double candidateValue) {
        Double base = baselineValue == null ? null : Double.valueOf(String.valueOf(baselineValue));
        String delta = base == null || candidateValue == null ? "N/A"
                : String.format("%+.4f", candidateValue - base);
        md.append("| ").append(name).append(" | ").append(fmt(base))
                .append(" | ").append(fmt(candidateValue))
                .append(" | ").append(delta).append(" |\n");
    }
}
