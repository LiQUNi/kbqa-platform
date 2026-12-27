package com.kbqa.kb.retrieval;

import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Reciprocal Rank Fusion（D-04 冻结：k=60，rank 从 1 起）。
 *
 * <p>规则：
 * <ul>
 *   <li>同一 chunk 在同一通道只计首次（最佳）名次，重复命中不叠加分数；</li>
 *   <li>只有一路命中时另一路贡献 0，仍参与融合（不丢弃单路候选）；</li>
 *   <li>tie-break 依次比较：denseRank（有值优先、小者优先）→ bm25Rank → chunkId 字典序。</li>
 * </ul>
 *
 * <p>融合分只表示“两路名次的组合”，不是答案概率，也不能与任何一路的原始分直接比较。
 * 两个输入列表都必须已按各自通道的分数排好序（本类只负责名次融合）。
 */
public final class RrfFusion {

    public static final int K = 60;

    private RrfFusion() {
    }

    /** 一条融合结果：chunk + 两路原始分（缺失为 null）+ 两路名次（0=该路未命中）+ 融合分。 */
    public record Fused(Chunk chunk, Double vectorScore, Double lexicalScore, Double bm25Score,
                        int denseRank, int bm25Rank, double score) {
    }

    /**
     * @param denseRanked  dense 通道候选（按分数降序）
     * @param bm25Ranked   bm25 通道候选（按分数降序）
     * @param limit        输出上限；<=0 表示不限
     */
    public static List<Fused> fuse(List<RetrievedChunk> denseRanked, List<RetrievedChunk> bm25Ranked, int limit) {
        Map<String, ChannelHit> hits = new LinkedHashMap<>();
        index(denseRanked, true, hits);
        index(bm25Ranked, false, hits);

        List<Fused> fused = new ArrayList<>();
        for (ChannelHit hit : hits.values()) {
            double score = 0;
            if (hit.denseRank > 0) score += 1d / (K + hit.denseRank);
            if (hit.bm25Rank > 0) score += 1d / (K + hit.bm25Rank);
            fused.add(new Fused(hit.chunk, hit.vectorScore, hit.lexicalScore, hit.bm25Score,
                    hit.denseRank, hit.bm25Rank, score));
        }
        fused.sort(Comparator.comparingDouble(Fused::score).reversed()
                .thenComparingInt(f -> f.denseRank() == 0 ? Integer.MAX_VALUE : f.denseRank())
                .thenComparingInt(f -> f.bm25Rank() == 0 ? Integer.MAX_VALUE : f.bm25Rank())
                .thenComparing(f -> f.chunk().getId()));
        if (limit > 0 && fused.size() > limit) {
            return List.copyOf(fused.subList(0, limit));
        }
        return List.copyOf(fused);
    }

    private static void index(List<RetrievedChunk> ranked, boolean dense, Map<String, ChannelHit> hits) {
        if (ranked == null) return;
        int rank = 0;
        for (RetrievedChunk candidate : ranked) {
            if (candidate == null || candidate.chunk() == null) continue;
            rank++;
            ChannelHit hit = hits.computeIfAbsent(candidate.chunk().getId(), id -> new ChannelHit(candidate.chunk()));
            if (dense) {
                if (hit.denseRank == 0) {
                    hit.denseRank = rank;
                    hit.vectorScore = candidate.vectorScore();
                    hit.lexicalScore = candidate.lexicalScore();
                }
            } else if (hit.bm25Rank == 0) {
                hit.bm25Rank = rank;
                hit.bm25Score = candidate.bm25Score();
            }
        }
    }

    private static final class ChannelHit {
        private final Chunk chunk;
        private int denseRank;
        private int bm25Rank;
        private Double vectorScore;
        private Double lexicalScore;
        private Double bm25Score;

        private ChannelHit(Chunk chunk) {
            this.chunk = chunk;
        }
    }
}
