package com.kbqa.kb.retrieval;

import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * RRF 冻结规则：k=60、rank 从 1、同 chunk 取首次名次、tie-break denseRank → bm25Rank → chunkId。
 * 分数用手算值断言（1/(60+rank)），不依赖实现内部累加顺序。
 */
class RrfFusionTest {

    private Chunk chunk(String id) {
        Chunk chunk = new Chunk("ver-1", "space-1", "doc-1", id, 0);
        chunk.setId(id);
        return chunk;
    }

    @Test
    void handComputedScoresRanksAndOrder() {
        List<RetrievedChunk> dense = List.of(
                RetrievedChunk.fromVector(chunk("a"), 0.9),
                RetrievedChunk.fromVector(chunk("b"), 0.8));
        List<RetrievedChunk> bm25 = List.of(
                RetrievedChunk.fromBm25(chunk("b"), 3.2),
                RetrievedChunk.fromBm25(chunk("c"), 2.1));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(dense, bm25, 10);

        assertEquals(List.of("b", "a", "c"), fused.stream().map(item -> item.chunk().getId()).toList());
        RrfFusion.Fused b = fused.get(0);
        assertEquals(2, b.denseRank());
        assertEquals(1, b.bm25Rank());
        assertEquals(1d / 62 + 1d / 61, b.score(), 1e-12);
        assertEquals(0.8, b.vectorScore());
        assertEquals(3.2, b.bm25Score());
        RrfFusion.Fused a = fused.get(1);
        assertEquals(1, a.denseRank());
        assertEquals(0, a.bm25Rank());
        assertEquals(1d / 61, a.score(), 1e-12);
        assertNull(a.bm25Score());
        RrfFusion.Fused c = fused.get(2);
        assertEquals(0, c.denseRank());
        assertEquals(2, c.bm25Rank());
        assertEquals(1d / 62, c.score(), 1e-12);
        assertNull(c.vectorScore());
    }

    @Test
    void duplicateChunkCountsFirstRankOnly() {
        List<RetrievedChunk> dense = List.of(
                RetrievedChunk.fromVector(chunk("a"), 0.9),
                RetrievedChunk.fromVector(chunk("a"), 0.85),
                RetrievedChunk.fromVector(chunk("b"), 0.7));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(dense, List.of(), 10);

        assertEquals(2, fused.size());
        RrfFusion.Fused a = fused.stream().filter(item -> "a".equals(item.chunk().getId()))
                .findFirst().orElseThrow();
        assertEquals(1, a.denseRank());
        assertEquals(1d / 61, a.score(), 1e-12); // 重复命中不叠加分数
        RrfFusion.Fused b = fused.stream().filter(item -> "b".equals(item.chunk().getId()))
                .findFirst().orElseThrow();
        assertEquals(3, b.denseRank()); // 名次按通道列表位置
        assertEquals(1d / 63, b.score(), 1e-12);
        assertEquals("a", fused.get(0).chunk().getId());
    }

    @Test
    void equalScoresPreferSmallerDenseRank() {
        // y: dense 2 + bm25 3；x: dense 3 + bm25 2 → 1/62+1/63 相同，denseRank 小者先
        List<RetrievedChunk> dense = List.of(
                RetrievedChunk.fromVector(chunk("d1"), 0.9),
                RetrievedChunk.fromVector(chunk("y"), 0.8),
                RetrievedChunk.fromVector(chunk("x"), 0.7));
        List<RetrievedChunk> bm25 = List.of(
                RetrievedChunk.fromBm25(chunk("b1"), 5.0),
                RetrievedChunk.fromBm25(chunk("x"), 4.0),
                RetrievedChunk.fromBm25(chunk("y"), 3.0));

        List<RrfFusion.Fused> fused = RrfFusion.fuse(dense, bm25, 10);

        assertEquals(1d / 62 + 1d / 63, fused.get(0).score(), 1e-12);
        assertEquals(1d / 62 + 1d / 63, fused.get(1).score(), 1e-12);
        assertEquals(List.of("y", "x"), List.of(fused.get(0).chunk().getId(), fused.get(1).chunk().getId()));
    }

    @Test
    void limitTruncatesAndEmptyInputStaysEmpty() {
        List<RetrievedChunk> dense = List.of(
                RetrievedChunk.fromVector(chunk("a"), 0.9),
                RetrievedChunk.fromVector(chunk("b"), 0.8));

        assertEquals(1, RrfFusion.fuse(dense, List.of(), 1).size());
        assertTrue(RrfFusion.fuse(List.of(), List.of(), 5).isEmpty());
    }
}
