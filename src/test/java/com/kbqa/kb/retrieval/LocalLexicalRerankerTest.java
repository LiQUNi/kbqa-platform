package com.kbqa.kb.retrieval;

import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 本地确定性重排器：有界（20→8）、过期/异常/空结果三种反例都回退原顺序且不伪造分数。
 */
class LocalLexicalRerankerTest {

    private RetrievedChunk candidate(String id, String content, String heading) {
        Chunk chunk = new Chunk("ver-1", "space-1", "doc-1", content, 0);
        chunk.setId(id);
        chunk.setHeading(heading);
        return RetrievedChunk.fromVector(chunk, 0.5);
    }

    private List<String> ids(List<RetrievedChunk> chunks) {
        return chunks.stream().map(chunk -> chunk.chunk().getId()).toList();
    }

    @Test
    void ordersByFieldCoverageAndRecordsPerCandidateScores() {
        RetrievedChunk weak = candidate("c1", "行李 破损 申报", null);
        RetrievedChunk strong = candidate("c2", "退款 时限 72 小时", "退款政策");

        Reranker.Result result = new LocalLexicalReranker().rerank("退款 时限", List.of(weak, strong));

        assertNull(result.fallbackReason());
        assertEquals(LocalLexicalReranker.MODEL_ID, result.model());
        assertTrue(result.elapsedMs() >= 0);
        assertEquals(List.of("c2", "c1"), ids(result.chunks()));
        assertEquals(2, result.scores().size());
        assertEquals(result.scores().get(0).score(), result.chunks().get(0).rerankScore(), 1e-12);
        assertTrue(result.chunks().get(0).rerankScore() > result.chunks().get(1).rerankScore());
    }

    @Test
    void capsCandidatesAndOutput() {
        List<RetrievedChunk> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) {
            many.add(candidate("c" + i, "退款 时限 内容 " + i, null));
        }

        Reranker.Result result = new LocalLexicalReranker().rerank("退款 时限", many);

        assertEquals(25, many.size());
        assertEquals(LocalLexicalReranker.MAX_CANDIDATES, result.scores().size());
        assertEquals(LocalLexicalReranker.MAX_OUTPUT, result.chunks().size());
    }

    @Test
    void deadlineExceededFallsBackToInputOrderWithoutScores() {
        List<RetrievedChunk> candidates = List.of(
                candidate("c1", "退款", null),
                candidate("c2", "时限", null));

        Reranker.Result result = new LocalLexicalReranker(-1).rerank("退款 时限", candidates);

        assertTrue(result.fallback());
        assertTrue(result.fallbackReason().startsWith("deadline-"));
        assertTrue(result.scores().isEmpty());
        assertEquals(List.of("c1", "c2"), ids(result.chunks()));
        assertNull(result.chunks().get(0).rerankScore());
    }

    @Test
    void exceptionFallsBackToInputOrder() {
        LocalLexicalReranker exploding = new LocalLexicalReranker() {
            @Override
            protected double score(String query, RetrievedChunk candidate) {
                throw new IllegalStateException("boom");
            }
        };

        Reranker.Result result = exploding.rerank("退款", List.of(candidate("c1", "退款", null)));

        assertTrue(result.fallbackReason().startsWith("exception-"));
        assertEquals(List.of("c1"), ids(result.chunks()));
        assertTrue(result.scores().isEmpty());
        assertNull(result.chunks().get(0).rerankScore());
    }

    @Test
    void nonFiniteScoreFallsBackAsEmptyResult() {
        LocalLexicalReranker notANumber = new LocalLexicalReranker() {
            @Override
            protected double score(String query, RetrievedChunk candidate) {
                return Double.NaN;
            }
        };

        Reranker.Result result = notANumber.rerank("退款", List.of(candidate("c1", "退款", null)));

        assertEquals("empty-result", result.fallbackReason());
        assertEquals(List.of("c1"), ids(result.chunks()));
    }

    @Test
    void emptyCandidatesStayEmptyWithoutFallback() {
        Reranker.Result result = new LocalLexicalReranker().rerank("退款", List.of());

        assertTrue(result.chunks().isEmpty());
        assertNull(result.fallbackReason());
        assertTrue(result.scores().isEmpty());
    }
}
