package com.kbqa.eval;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.entity.KnowledgeSpace;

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
import java.util.Optional;
import java.util.Set;

/**
 * 用冻结的 S1 协议对新协议数据跑“未改造检索”对照（S1-AC-06）。
 *
 * <p>只做检索：调用未改造的 {@link KnowledgeBaseService#searchChunks}（K=5），
 * 不经过 Prompt、不调用任何外部模型，因此可复跑、0 成本；输出逐题轨迹、聚合指标和可重放 manifest。
 *
 * <p>命中判定不看相似度分数，而看 chunk 与证据在原文件上的字符区间重叠（见 {@link ChunkEvidenceMatcher}）。
 * 指标口径见 {@link RetrievalMetrics}。
 */
public class ProtocolEvalRunner {

    public static final Path DEFAULT_REPORT_DIR = Path.of("docs", "kbqa-optimization-v1", "eval");
    private static final int K = RetrievalMetrics.DEFAULT_K;

    /** 写进 manifest 的代码文件：检索实现 + 本批评测实现。 */
    private static final List<String> CODE_FILES = List.of(
            "src/main/java/com/kbqa/eval/RetrievalMetrics.java",
            "src/main/java/com/kbqa/eval/ProtocolCase.java",
            "src/main/java/com/kbqa/eval/ProtocolEvidence.java",
            "src/main/java/com/kbqa/eval/ProtocolDataset.java",
            "src/main/java/com/kbqa/eval/ChunkEvidenceMatcher.java",
            "src/main/java/com/kbqa/eval/ProtocolEvalRunner.java",
            "src/main/java/com/kbqa/kb/KnowledgeBaseService.java",
            "src/main/java/com/kbqa/config/VectorStoreConfig.java");

    private final KnowledgeBaseService kbService;
    private final ProtocolDataset dataset;
    private final ChunkEvidenceMatcher matcher;
    private final ObjectMapper objectMapper;

    public ProtocolEvalRunner(KnowledgeBaseService kbService, ProtocolDataset dataset,
                              ChunkEvidenceMatcher matcher, ObjectMapper objectMapper) {
        this.kbService = kbService;
        this.dataset = dataset;
        this.matcher = matcher;
        this.objectMapper = objectMapper;
    }

    // ------------------------------------------------------------------ 播种

    public record SeededDoc(String docKey, String documentId, String versionId) {
    }

    public record SeededSpaces(Map<String, String> spaceIds, Map<String, SeededDoc> docs) {

        public SeededDoc docOf(String chunkDocumentId, String chunkVersionId) {
            for (SeededDoc doc : docs.values()) {
                if (doc.documentId().equals(chunkDocumentId) && doc.versionId().equals(chunkVersionId)) {
                    return doc;
                }
            }
            return null;
        }
    }

    /**
     * 按协议顺序建空间、灌文档：先传的是历史版本，后传的是当前有效版本。
     *
     * <p>幂等：同名且内容 hash 相同的文档不重复上传，重跑不会改变空间内容。
     */
    public SeededSpaces seedSpaces() throws IOException {
        return seedSpaces(kbService, "");
    }

    /**
     * 用指定服务与空间名后缀播种。
     *
     * <p>S3-C 的 F 组（固定窗口 vs 结构化切分）需要在同一 JVM、同一向量库里并存两套空间：
     * 切分策略来自 {@link com.kbqa.kb.VersionIntentCreator} 注入的 bean，因此由调用方传入
     * 使用不同策略构造的服务实例，并用后缀区分空间名；其余流程与 {@link #seedSpaces()} 完全一致。
     */
    public SeededSpaces seedSpaces(KnowledgeBaseService seeder, String spaceSuffix) throws IOException {
        String suffix = spaceSuffix == null ? "" : spaceSuffix;
        Map<String, String> spaceIds = new LinkedHashMap<>();
        Map<String, SeededDoc> docs = new LinkedHashMap<>();
        for (Map.Entry<String, ProtocolDataset.ProtocolSpec.SpaceSpec> entry : dataset.spec().spaces().entrySet()) {
            ProtocolDataset.ProtocolSpec.SpaceSpec spec = entry.getValue();
            String spaceName = spec.spaceName() + suffix;
            String spaceId = kbService.listSpaces().stream()
                    .filter(space -> spaceName.equals(space.getName()))
                    .map(KnowledgeSpace::getId)
                    .findFirst()
                    .orElseGet(() -> seeder.createSpace(spaceName, "S1 协议对照空间", null, null).getId());
            spaceIds.put(entry.getKey(), spaceId);
            for (String docKey : spec.seedDocKeys()) {
                docs.put(docKey, seedDoc(seeder, spaceId, docKey));
            }
        }
        return new SeededSpaces(Map.copyOf(spaceIds), Map.copyOf(docs));
    }

    private SeededDoc seedDoc(KnowledgeBaseService seeder, String spaceId, String docKey) throws IOException {
        String path = dataset.docPaths().get(docKey);
        Path file = Path.of(path);
        String filename = file.getFileName().toString();
        byte[] bytes = Files.readAllBytes(file);
        String hash = ProtocolDataset.sha256Hex(bytes);

        Optional<Document> existing = seeder.listDocuments(spaceId).stream()
                .filter(doc -> filename.equals(doc.getFilename()))
                .findFirst();
        if (existing.isPresent()) {
            boolean sameContent = seeder.getDocumentVersions(existing.get().getId()).stream()
                    .anyMatch(version -> hash.equalsIgnoreCase(version.getContentHash()));
            if (sameContent) {
                DocumentVersion active = seeder.getActiveVersion(existing.get().getId());
                return new SeededDoc(docKey, existing.get().getId(), active.getId());
            }
        }
        Document uploaded = seeder.uploadDocument(spaceId,
                new EvalRunner.ByteArrayMultipartFile(filename, bytes));
        DocumentVersion active = seeder.getActiveVersion(uploaded.getId());
        return new SeededDoc(docKey, uploaded.getId(), active.getId());
    }

    // ------------------------------------------------------------------ 指标

    public record RetrievedChunk(int rank, String chunkId, String docKey, int chunkIndex,
                                 int charStart, int charEnd, List<String> matchedEvidence) {
    }

    public record CaseTrace(String id, String split, String spaceKey, boolean answerable,
                            String queryMode, String query, long latencyMs,
                            List<RetrievedChunk> retrieved,
                            List<String> requiredEvidence, List<String> matchedEvidence,
                            List<String> missedEvidence,
                            Double recallAtK, Double precisionAtK, Double mrrAtK, Double ndcgAtK,
                            Boolean completeCoverage, Boolean docHitAt5, String excluded) {
    }

    public record SplitResult(String split, int caseCount, int answerableCases, int refusalCases,
                              int zeroDenominator, int idcgZero, int shortfallCases,
                              int multiEvidenceCases, int multiEvidenceComplete, int casesWithAnyHit,
                              Double recallAtK, Double precisionAtK, Double mrrAtK, Double ndcgAtK,
                              Double docHitAt5Rate, long p95LatencyMs, int latencySamples,
                              List<CaseTrace> cases) {
    }

    public SplitResult runSplit(String split, SeededSpaces seeded) {
        List<ProtocolCase> cases = dataset.casesOf(split);
        if (cases.isEmpty()) {
            throw new IllegalStateException("拆分 " + split + " 没有用例");
        }
        List<CaseTrace> traces = new ArrayList<>();
        List<Double> recalls = new ArrayList<>();
        List<Double> precisions = new ArrayList<>();
        List<Double> mrrs = new ArrayList<>();
        List<Double> ndcgs = new ArrayList<>();
        List<Double> docHits = new ArrayList<>();
        List<Long> latencies = new ArrayList<>();
        int answerableCount = 0;
        int zeroDenominator = 0;
        int idcgZero = 0;
        int shortfallCases = 0;
        int multiCases = 0;
        int multiComplete = 0;
        int withAnyHit = 0;

        for (ProtocolCase testCase : cases) {
            String spaceId = seeded.spaceIds().get(testCase.spaceKey());
            if (spaceId == null) {
                throw new IllegalStateException("用例 " + testCase.id() + " 的空间未播种: " + testCase.spaceKey());
            }
            String query = testCase.multiTurn()
                    ? String.join("\n", testCase.turns())
                    : testCase.question();
            String queryMode = testCase.multiTurn() ? "multi-turn-concat" : "single-turn";

            long startedAt = System.nanoTime();
            List<Chunk> chunks = kbService.searchChunks(spaceId, query, K);
            long latencyMs = Math.max(0L, Math.round((System.nanoTime() - startedAt) / 1_000_000d));
            latencies.add(latencyMs);

            Map<String, Integer> grades = dataset.relevantGrades(testCase.id());
            List<RetrievedChunk> retrieved = new ArrayList<>();
            List<RetrievalMetrics.RankedChunk> ranked = new ArrayList<>();
            int rank = 0;
            for (Chunk chunk : chunks) {
                rank++;
                SeededDoc doc = seeded.docOf(chunk.getDocumentId(), chunk.getVersionId());
                List<String> hits = new ArrayList<>();
                if (doc != null) {
                    boolean hasRange = chunk.getCharStart() != null && chunk.getCharEnd() != null;
                    int[] range = hasRange
                            ? new int[]{chunk.getCharStart(), chunk.getCharEnd()}
                            : matcher.chunkRange(matcher.text(doc.docKey()).length(), chunk.getChunkIndex());
                    for (String evidenceId : grades.keySet()) {
                        ProtocolEvidence evidence = dataset.evidence().get(evidenceId);
                        if (!doc.docKey().equals(evidence.docKey())) continue;
                        boolean hit = hasRange
                                ? matcher.matches(doc.docKey(), range[0], range[1], evidence)
                                : matcher.matches(doc.docKey(), chunk.getChunkIndex(), evidence);
                        if (hit) {
                            hits.add(evidenceId);
                        }
                    }
                    retrieved.add(new RetrievedChunk(rank, chunk.getId(), doc.docKey(), chunk.getChunkIndex(),
                            range[0], range[1], List.copyOf(hits)));
                } else {
                    retrieved.add(new RetrievedChunk(rank, chunk.getId(), null, chunk.getChunkIndex(),
                            -1, -1, List.of()));
                }
                ranked.add(new RetrievalMetrics.RankedChunk(chunk.getId(), new LinkedHashSet<>(hits)));
            }

            boolean excluded = grades.isEmpty();
            Set<String> matched = new LinkedHashSet<>();
            RetrievalMetrics.topK(ranked, K).forEach(chunk -> matched.addAll(chunk.hits()));
            Double recall = null;
            Double precision = null;
            Double mrr = null;
            Double ndcg = null;
            Boolean complete = null;
            if (excluded) {
                zeroDenominator++;
                idcgZero++;
            } else {
                answerableCount++;
                recall = RetrievalMetrics.recallAtK(ranked, grades.size(), K);
                precision = RetrievalMetrics.precisionAtK(ranked, K);
                mrr = RetrievalMetrics.mrrAtK(ranked, K);
                ndcg = RetrievalMetrics.ndcgAtK(ranked, grades, K);
                recalls.add(recall);
                precisions.add(precision);
                mrrs.add(mrr);
                ndcgs.add(ndcg);
                if (!matched.isEmpty()) {
                    withAnyHit++;
                }
                if (grades.size() >= 2) {
                    multiCases++;
                    complete = RetrievalMetrics.completeCoverage(ranked, grades.keySet(), K);
                    if (complete) {
                        multiComplete++;
                    }
                }
            }
            if (RetrievalMetrics.shortfall(ranked, K) > 0) {
                shortfallCases++;
            }

            Boolean docHit = null;
            if (testCase.answerable()) {
                Set<String> expectedDocIds = new LinkedHashSet<>();
                for (String docKey : testCase.docKeys()) {
                    SeededDoc doc = seeded.docs().get(docKey);
                    if (doc != null) {
                        expectedDocIds.add(doc.documentId());
                    }
                }
                if (!expectedDocIds.isEmpty()) {
                    docHit = chunks.stream().anyMatch(chunk -> expectedDocIds.contains(chunk.getDocumentId()));
                    docHits.add(docHit ? 1d : 0d);
                }
            }

            List<String> missed = new ArrayList<>();
            grades.keySet().stream().filter(evidenceId -> !matched.contains(evidenceId)).forEach(missed::add);

            traces.add(new CaseTrace(testCase.id(), split, testCase.spaceKey(), testCase.answerable(),
                    queryMode, query, latencyMs, List.copyOf(retrieved),
                    List.copyOf(grades.keySet()), List.copyOf(matched), List.copyOf(missed),
                    recall, precision, mrr, ndcg, complete, docHit,
                    excluded ? "zero-denominator" : null));
        }

        return new SplitResult(split, cases.size(), answerableCount, cases.size() - answerableCount,
                zeroDenominator, idcgZero, shortfallCases, multiCases, multiComplete, withAnyHit,
                mean(recalls), mean(precisions), mean(mrrs), mean(ndcgs), mean(docHits),
                RetrievalMetrics.p95NearestRank(latencies), latencies.size(), List.copyOf(traces));
    }

    private static Double mean(List<Double> values) {
        return values.isEmpty() ? null : values.stream().mapToDouble(Double::doubleValue).average().orElse(0d);
    }

    // ------------------------------------------------------------------ 输出

    public void writeArtifacts(List<SplitResult> splits, SeededSpaces seeded) throws IOException {
        Files.createDirectories(DEFAULT_REPORT_DIR);
        ObjectMapper json = objectMapper.copy().setSerializationInclusion(JsonInclude.Include.NON_NULL);
        for (SplitResult split : splits) {
            StringBuilder body = new StringBuilder();
            for (CaseTrace trace : split.cases()) {
                body.append(json.writeValueAsString(trace)).append('\n');
            }
            Path file = DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-" + split.split() + ".jsonl");
            Files.writeString(file, body.toString(), StandardCharsets.UTF_8);
        }
        Files.writeString(DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-report.md"),
                renderReport(splits, seeded), StandardCharsets.UTF_8);
        json.writerWithDefaultPrettyPrinter().writeValue(
                DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-manifest.json").toFile(),
                buildManifest(splits, seeded));
    }

    String renderReport(List<SplitResult> splits, SeededSpaces seeded) {
        StringBuilder md = new StringBuilder();
        md.append("# S1 同协议未改造检索基线（").append(dataset.spec().protocolVersion()).append("）\n\n");
        md.append("- 生成时间：").append(Instant.now()).append('\n');
        md.append("- 数据集版本：").append(dataset.spec().datasetVersion())
                .append("；K=").append(K).append('\n');
        md.append("- 检索实现：未改造 `KnowledgeBaseService.searchChunks` + memory 词法向量库")
                .append("（无 embedding、无 Prompt、无外部调用、成本 0）\n");
        md.append("- 命中口径：chunk 原文字符区间与证据行区间的重叠长度 ÷ 证据长度 ≥ ")
                .append(ChunkEvidenceMatcher.MIN_OVERLAP_RATIO).append("，不用相似度冒充命中\n");
        md.append("- 多轮用例：各 turn 以换行拼接后执行一次 top-5 检索（")
                .append("分母仍为该 query 全部必需证据）\n");
        md.append("- nDCG：一个 chunk 占一个排名，取它首次覆盖证据中的最大 grade；同一证据只在首次命中处计一次\n");
        md.append("- 冻结数据未改，hash 见 `baseline-s1-metrics-manifest.json`\n\n");

        md.append("## 汇总\n\n");
        md.append("| 指标 |");
        splits.forEach(split -> md.append(' ').append(split.split()).append(" |"));
        md.append("\n|---|");
        splits.forEach(split -> md.append("---|"));
        md.append('\n');
        row(md, "用例数", splits, split -> String.valueOf(split.caseCount()));
        row(md, "可答 / 拒答", splits,
                split -> split.answerableCases() + " / " + split.refusalCases());
        row(md, "Recall@5", splits, split -> fmt(split.recallAtK()));
        row(md, "Precision@5", splits, split -> fmt(split.precisionAtK()));
        row(md, "MRR@5", splits, split -> fmt(split.mrrAtK()));
        row(md, "nDCG@5", splits, split -> fmt(split.ndcgAtK()));
        row(md, "旧 Hit@5（文档级，另报）", splits, split -> fmt(split.docHitAt5Rate()));
        row(md, "多跳完整覆盖", splits,
                split -> split.multiEvidenceComplete() + " / " + split.multiEvidenceCases());
        row(md, "有任一命中证据的用例", splits, split -> String.valueOf(split.casesWithAnyHit()));
        row(md, "P95 延迟（ms，nearest-rank）", splits,
                split -> split.p95LatencyMs() + "（n=" + split.latencySamples() + "）");
        md.append('\n');

        md.append("## 覆盖与排除（不静默丢样本）\n\n");
        md.append("| 项 |");
        splits.forEach(split -> md.append(' ').append(split.split()).append(" |"));
        md.append("\n|---|");
        splits.forEach(split -> md.append("---|"));
        md.append('\n');
        row(md, "零分母（无 grade≥2 证据，排除并单列）", splits,
                split -> String.valueOf(split.zeroDenominator()));
        row(md, "IDCG=0（排除并单列）", splits, split -> String.valueOf(split.idcgZero()));
        row(md, "检索结果不足 K 的请求数", splits, split -> String.valueOf(split.shortfallCases()));
        md.append('\n');

        md.append("## 逐题轨迹\n\n");
        for (SplitResult split : splits) {
            md.append("- ").append(split.split()).append("：`baseline-s1-metrics-")
                    .append(split.split()).append(".jsonl`（").append(split.caseCount()).append(" 行）\n");
        }
        md.append('\n');

        md.append("## 空间播种（按协议顺序，历史版本在前）\n\n");
        dataset.spec().spaces().forEach((spaceKey, spec) -> {
            md.append("- ").append(spaceKey).append("（").append(spec.spaceName()).append("）：");
            List<String> docs = new ArrayList<>();
            for (String docKey : spec.seedDocKeys()) {
                SeededDoc doc = seeded.docs().get(docKey);
                docs.add(docKey + "（chunks=" + chunkCount(doc) + "）");
            }
            md.append(String.join("、", docs)).append('\n');
        });
        md.append('\n');

        md.append("## 说明与限制\n\n");
        md.append("1. 这是**未改造检索**的对照，不是优化后成绩；词法检索没有同义词/语义能力，分数不能外推。\n");
        md.append("2. 每个空间只有 2–13 个 chunk，K=5 已覆盖相当比例；Recall 偏高主要来自语料规模小与")
                .append("查询-原文词面高度重合，不代表语义检索能力，也不能当作优化后的上限。\n");
        md.append("3. memory 向量库按插入顺序编号，同分并列时的先后取决于哈希表遍历顺序；")
                .append("本报告记录的是本次实际轨迹，重跑顺序在同环境内可复现。\n");
        md.append("4. 本批未做任何检索参数或 Prompt 调参，未访问 Holdout 调整任何东西。\n");
        md.append("5. 拒答/不可答用例只参与延迟与“不足 K”统计，不进入 Recall/Precision/MRR/nDCG 平均。\n");
        md.append("6. 人工逐题复核（S1-AC-02/04）不在本批范围内，本报告不替代人工结论。\n");
        return md.toString();
    }

    private interface Column {
        String value(SplitResult split);
    }

    private static void row(StringBuilder md, String name, List<SplitResult> splits, Column column) {
        md.append("| ").append(name).append(" |");
        for (SplitResult split : splits) {
            md.append(' ').append(column.value(split)).append(" |");
        }
        md.append('\n');
    }

    private static String fmt(Double value) {
        return value == null ? "N/A" : String.format("%.4f", value);
    }

    Map<String, Object> buildManifest(List<SplitResult> splits, SeededSpaces seeded) throws IOException {
        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("generatedAt", Instant.now().toString());
        manifest.put("protocolVersion", dataset.spec().protocolVersion());
        manifest.put("datasetVersion", dataset.spec().datasetVersion());
        manifest.put("k", K);
        manifest.put("retrieval", retrievalConfig());
        manifest.put("spaces", spaceSeeds(seeded));
        Map<String, Object> caseCounts = new LinkedHashMap<>();
        splits.forEach(split -> caseCounts.put(split.split(), split.caseCount()));
        manifest.put("caseCounts", caseCounts);
        manifest.put("dataFiles", dataset.dataFileHashes());
        manifest.put("codeFiles", codeFileHashes());
        manifest.put("externalCalls", 0);
        manifest.put("costMicros", 0);
        return manifest;
    }

    private Map<String, Object> retrievalConfig() {
        Map<String, Object> retrieval = new LinkedHashMap<>();
        retrieval.put("vectorStore", "memory-lexical");
        retrieval.put("embeddingModel", "none");
        retrieval.put("prompt", "none");
        retrieval.put("topK", K);
        retrieval.put("chunkSize", ChunkEvidenceMatcher.CHUNK_SIZE);
        retrieval.put("chunkOverlap", ChunkEvidenceMatcher.CHUNK_OVERLAP);
        retrieval.put("hitRule", "char-offset-overlap");
        retrieval.put("minOverlapRatio", ChunkEvidenceMatcher.MIN_OVERLAP_RATIO);
        retrieval.put("ndcgAttribution", "one chunk per rank; max grade among newly covered evidence; evidence credited once");
        retrieval.put("multiTurnQuery", "turns joined by \\n, single top-K retrieval");
        retrieval.put("p95", "nearest-rank over all executed queries");
        return retrieval;
    }

    private List<Map<String, Object>> spaceSeeds(SeededSpaces seeded) {
        List<Map<String, Object>> spaces = new ArrayList<>();
        dataset.spec().spaces().forEach((spaceKey, spec) -> {
            Map<String, Object> space = new LinkedHashMap<>();
            space.put("spaceKey", spaceKey);
            space.put("spaceName", spec.spaceName());
            space.put("seedDocKeys", spec.seedDocKeys());
            List<Map<String, Object>> docs = new ArrayList<>();
            for (String docKey : spec.seedDocKeys()) {
                SeededDoc doc = seeded.docs().get(docKey);
                Map<String, Object> info = new LinkedHashMap<>();
                info.put("docKey", docKey);
                info.put("path", dataset.docPaths().get(docKey));
                info.put("sha256", dataset.docHashes().get(docKey));
                info.put("activeVersionChunkCount", chunkCount(doc));
                docs.add(info);
            }
            space.put("documents", docs);
            spaces.add(space);
        });
        return spaces;
    }

    private Integer chunkCount(SeededDoc doc) {
        return kbService.getDocumentVersions(doc.documentId()).stream()
                .filter(version -> version.getId().equals(doc.versionId()))
                .map(DocumentVersion::getChunkCount)
                .findFirst()
                .orElse(null);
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
}
