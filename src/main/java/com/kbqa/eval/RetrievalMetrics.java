package com.kbqa.eval;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * S1 检索指标（协议 {@code s1-metrics-v1}，K=5）。
 *
 * <p>口径与 {@code protocol.json} / 标注指南 §11 一致：
 * <ul>
 *   <li>Recall@K：命中的<b>不同</b>相关证据数 / 该 query 全部相关证据数（grade≥2）；分母为 0 必须由调用方排除并单列，本类直接报错，绝不静默记 0；</li>
 *   <li>Precision@K：命中相关证据的位置数 / K（不足 K 按空位不相关）；</li>
 *   <li>MRR@K：首个命中相关证据的排名倒数，未中为 0；</li>
 *   <li>nDCG@K：gain=2^grade−1，折损 log2(rank+1)；一个 chunk 占一个排名，取它首次覆盖证据中的最大 grade 作增益，同一证据只在首次命中处计一次（因此 nDCG 不会超过 1）；IDCG=0 直接报错；</li>
 *   <li>多跳完整覆盖：≥2 条必需证据全部命中才算完整；</li>
 *   <li>P95：nearest-rank，第 ceil(0.95×n) 项。</li>
 * </ul>
 *
 * <p>“同 chunkId 只计一次”：排名里重复出现的同一 chunk 只保留首次出现，后续排名前移。
 */
public final class RetrievalMetrics {

    public static final int DEFAULT_K = 5;

    private RetrievalMetrics() {
    }

    /** 一条检索结果：chunkId 用于去重，hits 是该 chunk 覆盖到的相关证据（只放 grade≥2 的）。 */
    public record RankedChunk(String chunkId, Set<String> hits) {

        public RankedChunk {
            hits = hits == null ? Set.of() : Set.copyOf(hits);
        }

        public boolean relevant() {
            return !hits.isEmpty();
        }
    }

    /** 截断到前 K 条，并按 chunkId 去重（保留首次出现）。 */
    public static List<RankedChunk> topK(List<RankedChunk> ranked, int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("K 必须为正数: " + k);
        }
        List<RankedChunk> result = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (RankedChunk chunk : ranked) {
            if (result.size() >= k) {
                break;
            }
            if (chunk == null || !seen.add(chunk.chunkId())) {
                continue;
            }
            result.add(chunk);
        }
        return result;
    }

    /** 返回结果少于 K 条的空位数（协议要求单列“不足 K”）。 */
    public static int shortfall(List<RankedChunk> ranked, int k) {
        return Math.max(0, k - topK(ranked, k).size());
    }

    public static double recallAtK(List<RankedChunk> ranked, int relevantEvidenceCount, int k) {
        if (relevantEvidenceCount <= 0) {
            throw new IllegalArgumentException("零分母：该 query 没有 grade≥2 的证据，应排除并单列，不能记 0");
        }
        Set<String> covered = new LinkedHashSet<>();
        topK(ranked, k).forEach(chunk -> covered.addAll(chunk.hits()));
        if (covered.size() > relevantEvidenceCount) {
            throw new IllegalStateException("命中证据数 " + covered.size()
                    + " 超过相关证据总数 " + relevantEvidenceCount + "，qrels 与检索结果不一致");
        }
        return (double) covered.size() / relevantEvidenceCount;
    }

    public static double precisionAtK(List<RankedChunk> ranked, int k) {
        if (k <= 0) {
            throw new IllegalArgumentException("K 必须为正数: " + k);
        }
        long hitPositions = topK(ranked, k).stream().filter(RankedChunk::relevant).count();
        return (double) hitPositions / k;
    }

    /** 首个命中相关证据的排名（1 起），未中返回 0。 */
    public static int firstHitRank(List<RankedChunk> ranked, int k) {
        List<RankedChunk> top = topK(ranked, k);
        for (int i = 0; i < top.size(); i++) {
            if (top.get(i).relevant()) {
                return i + 1;
            }
        }
        return 0;
    }

    public static double mrrAtK(List<RankedChunk> ranked, int k) {
        int rank = firstHitRank(ranked, k);
        return rank == 0 ? 0d : 1d / rank;
    }

    /**
     * nDCG@K。
     *
     * @param grades 该 query 全部相关证据的 grade（grade≥2），即 IDCG 的输入
     */
    public static double ndcgAtK(List<RankedChunk> ranked, Map<String, Integer> grades, int k) {
        if (grades == null || grades.isEmpty()) {
            throw new IllegalArgumentException("IDCG=0：该 query 没有相关证据，应排除并单列");
        }
        List<RankedChunk> top = topK(ranked, k);
        Set<String> credited = new LinkedHashSet<>();
        double dcg = 0d;
        for (int i = 0; i < top.size(); i++) {
            // 一个 chunk 是排名上的一个位置：取它首次覆盖到的证据里的最大 grade 作为该位置增益。
            // 多条证据在同一 chunk 命中不叠加（否则 DCG 会超过 IDCG，nDCG>1 失去意义）。
            int bestGrade = 0;
            for (String evidenceId : top.get(i).hits()) {
                if (!credited.add(evidenceId)) {
                    continue;
                }
                Integer grade = grades.get(evidenceId);
                if (grade == null) {
                    throw new IllegalArgumentException("证据 " + evidenceId + " 不在 qrels 里，无法计算 nDCG");
                }
                bestGrade = Math.max(bestGrade, grade);
            }
            if (bestGrade > 0) {
                dcg += (Math.pow(2, bestGrade) - 1d) / (Math.log(i + 2) / Math.log(2));
            }
        }
        double idcg = idealDcg(grades.values(), k);
        return dcg / idcg;
    }

    /** IDCG：相关证据按 grade 降序取前 K 项。 */
    public static double idealDcg(Iterable<Integer> grades, int k) {
        List<Integer> sorted = new ArrayList<>();
        grades.forEach(sorted::add);
        sorted.sort((a, b) -> Integer.compare(b, a));
        double idcg = 0d;
        for (int i = 0; i < Math.min(k, sorted.size()); i++) {
            idcg += (Math.pow(2, sorted.get(i)) - 1d) / (Math.log(i + 2) / Math.log(2));
        }
        return idcg;
    }

    /** 多跳完整覆盖：必需证据全部命中；必需集合为空时报错（该 query 不适用）。 */
    public static boolean completeCoverage(List<RankedChunk> ranked, Set<String> requiredEvidenceIds, int k) {
        if (requiredEvidenceIds == null || requiredEvidenceIds.isEmpty()) {
            throw new IllegalArgumentException("该 query 没有必需证据，多跳完整覆盖不适用");
        }
        Set<String> covered = new LinkedHashSet<>();
        topK(ranked, k).forEach(chunk -> covered.addAll(chunk.hits()));
        return covered.containsAll(requiredEvidenceIds);
    }

    /** nearest-rank P95：升序样本第 ceil(0.95×n) 项；空样本返回 0，样本数由调用方单列。 */
    public static long p95NearestRank(List<Long> latencies) {
        if (latencies == null || latencies.isEmpty()) {
            return 0L;
        }
        List<Long> sorted = new ArrayList<>(latencies);
        sorted.sort(Long::compareTo);
        int index = (int) Math.ceil(0.95d * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(index, sorted.size() - 1)));
    }
}
