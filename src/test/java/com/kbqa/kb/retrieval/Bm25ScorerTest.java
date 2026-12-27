package com.kbqa.kb.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S3-AC-02 的算法部分：BM25 手算对照。
 *
 * <p>参数与公式按 D-04 冻结（k1=1.2、b=0.75、idf=ln(1+(N-df+0.5)/(df+0.5))），
 * 期望值由公式手算后写成常量，不用实现自身再算一遍。
 */
class Bm25ScorerTest {

    @Test
    void tokenizerSplitsCjkBigramsAndAlnumWords() {
        List<String> tokens = Bm25Scorer.tokenize("退改 72h，出发前");
        assertTrue(tokens.contains("退改"));
        assertTrue(tokens.contains("出发"));
        assertTrue(tokens.contains("发前"));
        assertTrue(tokens.contains("72h"), "字母数字连续串整体成项");
        assertFalse(tokens.contains("，"));
        assertFalse(tokens.contains("72"), "数字与字母不拆开");
    }

    @Test
    void singleCjkCharKeptAndLongRunBecomesBigrams() {
        assertEquals(List.of("退"), Bm25Scorer.tokenize("退"));
        assertEquals(List.of("退款", "款时"), Bm25Scorer.tokenize("退款时"));
    }

    @Test
    void scoresMatchHandComputedBm25() {
        List<Bm25Scorer.Doc> docs = List.of(
                new Bm25Scorer.Doc("d1", "退款 时限"),
                new Bm25Scorer.Doc("d2", "退款 时限 规则 补充"));
        List<Bm25Scorer.Scored> ranked = Bm25Scorer.rank("退款 时限", docs);

        // N=2、avgdl=3、df=2 → idf=ln(1.2)≈0.1823215568（手算常量）
        double idf = 0.1823215567939546;
        double expectedD1 = 2 * (idf * (1 * (Bm25Scorer.K1 + 1))
                / (1 + Bm25Scorer.K1 * (1 - Bm25Scorer.B + Bm25Scorer.B * 2 / 3)));
        double expectedD2 = 2 * (idf * (1 * (Bm25Scorer.K1 + 1))
                / (1 + Bm25Scorer.K1 * (1 - Bm25Scorer.B + Bm25Scorer.B * 4 / 3)));

        assertEquals(2, ranked.size());
        assertEquals("d1", ranked.get(0).id(), "更短的文档（项密度高）应排前");
        assertEquals(expectedD1, ranked.get(0).score(), 1e-9);
        assertEquals(expectedD2, ranked.get(1).score(), 1e-9);
        // 该手算值同时验证 b 归一化确实生效：长短文档不同分
        assertTrue(ranked.get(0).score() > ranked.get(1).score());
    }

    @Test
    void tiesAreBrokenByChunkIdForDeterminism() {
        List<Bm25Scorer.Doc> docs = List.of(
                new Bm25Scorer.Doc("b", "退款 时限"),
                new Bm25Scorer.Doc("a", "退款 时限"));
        List<Bm25Scorer.Scored> ranked = Bm25Scorer.rank("退款 时限", docs);
        assertEquals(List.of("a", "b"), ranked.stream().map(Bm25Scorer.Scored::id).toList());
    }

    @Test
    void zeroMatchDocumentsAreExcludedInsteadOfScoredZero() {
        List<Bm25Scorer.Doc> docs = List.of(
                new Bm25Scorer.Doc("hit", "退款 时限"),
                new Bm25Scorer.Doc("miss", "行李 破损"));
        List<Bm25Scorer.Scored> ranked = Bm25Scorer.rank("退款", docs);
        assertEquals(1, ranked.size());
        assertEquals("hit", ranked.get(0).id());
    }

    @Test
    void emptyQueryOrDocsReturnsEmpty() {
        assertTrue(Bm25Scorer.rank("", List.of(new Bm25Scorer.Doc("a", "退款"))).isEmpty());
        assertTrue(Bm25Scorer.rank("退款", List.of()).isEmpty());
    }
}
