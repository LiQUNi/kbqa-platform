package com.kbqa.eval;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * S1-AC-05 的手算对照：每个断言都能在纸上重算。
 *
 * <p>grade 统一取 3（gain=2^3−1=7），IDCG(2 条)=7+7/log2(3)=11.41651…，便于人工核对。
 */
class RetrievalMetricsTest {

    private static final double SINGLE_IDCG_AT_RANK_1 = 7d;
    private static final double TWO_EVIDENCE_IDCG = 7d + 7d / (Math.log(3) / Math.log(2));

    private static RetrievalMetrics.RankedChunk chunk(String id, String... hits) {
        return new RetrievalMetrics.RankedChunk(id, Set.of(hits));
    }

    private static Map<String, Integer> grades(String... evidenceIds) {
        Map<String, Integer> map = new LinkedHashMap<>();
        for (String id : evidenceIds) {
            map.put(id, 3);
        }
        return map;
    }

    @Test
    void recallCountsDistinctEvidenceAcrossOverlappingChunks() {
        // 两个相邻 chunk 都覆盖 e1（切分重叠造成），只能算 1 条证据
        List<RetrievalMetrics.RankedChunk> ranked = List.of(
                chunk("c1", "e1"),
                chunk("c2", "e1"),
                chunk("c3", "e2"));

        // 手算：命中 e1、e2 → 2/2；命中位置 3 个 → 3/5；首个命中在 rank1 → MRR=1
        assertThat(RetrievalMetrics.recallAtK(ranked, 2, 5)).isEqualTo(1d);
        assertThat(RetrievalMetrics.precisionAtK(ranked, 5)).isEqualTo(0.6d);
        assertThat(RetrievalMetrics.mrrAtK(ranked, 5)).isEqualTo(1d);
        // 手算 DCG=7/1 + 7/log2(4)=10.5；IDCG=11.41651 → 0.9197
        assertThat(RetrievalMetrics.ndcgAtK(ranked, grades("e1", "e2"), 5))
                .isCloseTo(10.5d / TWO_EVIDENCE_IDCG, within(1e-9));
    }

    @Test
    void zeroDenominatorIsRejectedInsteadOfSilentlyScoredZero() {
        List<RetrievalMetrics.RankedChunk> ranked = List.of(chunk("c1"));

        assertThatThrownBy(() -> RetrievalMetrics.recallAtK(ranked, 0, 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("零分母");
        assertThatThrownBy(() -> RetrievalMetrics.ndcgAtK(ranked, Map.of(), 5))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("IDCG=0");
    }

    @Test
    void duplicateChunkIdCountsOnceAndLaterRanksMoveUp() {
        // 同一 chunk 重复出现：只保留第一次，后面的 c2 从 rank3 前移到 rank2
        List<RetrievalMetrics.RankedChunk> ranked = List.of(
                chunk("c1"),
                chunk("c1"),
                chunk("c2", "e1"));

        List<RetrievalMetrics.RankedChunk> top = RetrievalMetrics.topK(ranked, 5);
        assertThat(top).hasSize(2);
        assertThat(RetrievalMetrics.firstHitRank(ranked, 5)).isEqualTo(2);
        assertThat(RetrievalMetrics.mrrAtK(ranked, 5)).isEqualTo(0.5d);
        assertThat(RetrievalMetrics.precisionAtK(ranked, 5)).isEqualTo(0.2d);
        assertThat(RetrievalMetrics.shortfall(ranked, 5)).isEqualTo(3);
    }

    @Test
    void multiHopMissingOneEvidenceIsNotComplete() {
        List<RetrievalMetrics.RankedChunk> ranked = List.of(chunk("c1", "e1"));

        // 手算：命中 1/2；Precision=1/5；MRR=1；DCG=7、IDCG=11.41651 → 0.6131
        assertThat(RetrievalMetrics.recallAtK(ranked, 2, 5)).isEqualTo(0.5d);
        assertThat(RetrievalMetrics.completeCoverage(ranked, Set.of("e1", "e2"), 5)).isFalse();
        assertThat(RetrievalMetrics.completeCoverage(ranked, Set.of("e1"), 5)).isTrue();
        assertThat(RetrievalMetrics.ndcgAtK(ranked, grades("e1", "e2"), 5))
                .isCloseTo(7d / TWO_EVIDENCE_IDCG, within(1e-9));
    }

    @Test
    void oneChunkCoveringBothEvidenceTakesSingleGainAndNdcgStaysWithinOne() {
        // 同一 chunk 同时覆盖两条证据：Recall/完整覆盖按证据计，nDCG 只在排名上计一次最大增益
        List<RetrievalMetrics.RankedChunk> ranked = List.of(chunk("c1", "e1", "e2"));

        assertThat(RetrievalMetrics.recallAtK(ranked, 2, 5)).isEqualTo(1d);
        assertThat(RetrievalMetrics.completeCoverage(ranked, Set.of("e1", "e2"), 5)).isTrue();
        assertThat(RetrievalMetrics.ndcgAtK(ranked, grades("e1", "e2"), 5))
                .isCloseTo(7d / TWO_EVIDENCE_IDCG, within(1e-9))
                .isLessThanOrEqualTo(1d);
    }

    @Test
    void missScoresZeroAndSingleHitScoresOne() {
        List<RetrievalMetrics.RankedChunk> miss = List.of(chunk("c1"), chunk("c2"));
        assertThat(RetrievalMetrics.firstHitRank(miss, 5)).isZero();
        assertThat(RetrievalMetrics.mrrAtK(miss, 5)).isZero();
        assertThat(RetrievalMetrics.recallAtK(miss, 1, 5)).isZero();
        assertThat(RetrievalMetrics.ndcgAtK(miss, grades("e1"), 5)).isZero();

        List<RetrievalMetrics.RankedChunk> hit = List.of(chunk("c1", "e1"));
        assertThat(RetrievalMetrics.ndcgAtK(hit, grades("e1"), 5))
                .isCloseTo(7d / SINGLE_IDCG_AT_RANK_1, within(1e-9));
    }

    @Test
    void fewerThanKResultsKeepKAsPrecisionDenominator() {
        List<RetrievalMetrics.RankedChunk> ranked = List.of(chunk("c1", "e1"), chunk("c2"));

        assertThat(RetrievalMetrics.precisionAtK(ranked, 5)).isEqualTo(0.2d);
        assertThat(RetrievalMetrics.shortfall(ranked, 5)).isEqualTo(3);
        assertThat(RetrievalMetrics.shortfall(List.of(chunk("c1"), chunk("c2"), chunk("c3"),
                chunk("c4"), chunk("c5"), chunk("c6")), 5)).isZero();
    }

    @Test
    void hitsBeyondKAreIgnored() {
        List<RetrievalMetrics.RankedChunk> ranked = List.of(
                chunk("c1"), chunk("c2"), chunk("c3"), chunk("c4"), chunk("c5"), chunk("c6", "e1"));

        assertThat(RetrievalMetrics.recallAtK(ranked, 1, 5)).isZero();
        assertThat(RetrievalMetrics.mrrAtK(ranked, 5)).isZero();
    }

    @Test
    void recallRejectsMoreHitsThanQrels() {
        List<RetrievalMetrics.RankedChunk> ranked = List.of(chunk("c1", "e1", "e2"));

        assertThatThrownBy(() -> RetrievalMetrics.recallAtK(ranked, 1, 5))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void p95UsesNearestRank() {
        List<Long> twenty = java.util.stream.LongStream.rangeClosed(1, 20).boxed().toList();
        // ceil(0.95×20)=19 → 第 19 项
        assertThat(RetrievalMetrics.p95NearestRank(twenty)).isEqualTo(19L);
        // n=10 → ceil(9.5)=10 → 第 10 项（不插值）
        assertThat(RetrievalMetrics.p95NearestRank(
                java.util.stream.LongStream.rangeClosed(1, 10).boxed().toList())).isEqualTo(10L);
        assertThat(RetrievalMetrics.p95NearestRank(List.of(42L))).isEqualTo(42L);
        assertThat(RetrievalMetrics.p95NearestRank(List.of())).isZero();
    }

    @Test
    void idealDcgMatchesHandCalculation() {
        assertThat(RetrievalMetrics.idealDcg(List.of(3, 3), 5))
                .isCloseTo(TWO_EVIDENCE_IDCG, within(1e-9));
    }
}
