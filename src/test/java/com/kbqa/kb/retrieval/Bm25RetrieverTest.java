package com.kbqa.kb.retrieval;

import com.kbqa.kb.ChunkEligibility;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * 词项通道：只返回经资格复核的 active chunk，分数只标 bm25。
 */
class Bm25RetrieverTest {

    private Chunk chunk(String id, String content) {
        Chunk chunk = new Chunk("ver-1", "space-1", "doc-1", content, 0);
        chunk.setId(id);
        return chunk;
    }

    @Test
    void returnsOnlyCurrentChunksWithBm25ScoreOnly() {
        ChunkRepository repo = mock(ChunkRepository.class);
        ChunkEligibility eligibility = mock(ChunkEligibility.class);
        Chunk current = chunk("c1", "退款 时限 72 小时");
        Chunk stale = chunk("c2", "退款 时限 旧版本");
        when(repo.findBySpaceIdAndEnabledTrue("space-1")).thenReturn(List.of(current, stale));
        when(eligibility.isCurrent(any(Chunk.class), anyString(), any())).thenAnswer(inv ->
                "c1".equals(((Chunk) inv.getArgument(0)).getId()));

        Bm25Retriever.Result result = new Bm25Retriever(repo, eligibility)
                .search("space-1", "退款 时限", 5);

        assertEquals(Bm25Retriever.STATUS_OK, result.status());
        assertEquals(1, result.chunks().size());
        RetrievedChunk hit = result.chunks().get(0);
        assertEquals("c1", hit.chunk().getId());
        assertEquals(RetrievedChunk.SOURCE_BM25, hit.source());
        assertNotNull(hit.bm25Score());
        assertNull(hit.vectorScore());
        assertNull(hit.lexicalScore());
    }

    @Test
    void repositoryFailureDegradesInsteadOfThrowing() {
        ChunkRepository repo = mock(ChunkRepository.class);
        when(repo.findBySpaceIdAndEnabledTrue(anyString())).thenThrow(new IllegalStateException("db down"));
        Bm25Retriever.Result result = new Bm25Retriever(repo, mock(ChunkEligibility.class))
                .search("space-1", "退款", 5);
        assertEquals(Bm25Retriever.STATUS_UNAVAILABLE, result.status());
        assertTrue(result.chunks().isEmpty());
    }

    @Test
    void noMatchingTermsReturnsEmptyButOk() {
        ChunkRepository repo = mock(ChunkRepository.class);
        ChunkEligibility eligibility = mock(ChunkEligibility.class);
        when(eligibility.isCurrent(any(Chunk.class), anyString(), any())).thenReturn(true);
        when(repo.findBySpaceIdAndEnabledTrue("space-1")).thenReturn(List.of(chunk("c1", "行李 破损 申报")));
        Bm25Retriever.Result result = new Bm25Retriever(repo, eligibility).search("space-1", "退款", 5);
        assertEquals(Bm25Retriever.STATUS_OK, result.status());
        assertTrue(result.chunks().isEmpty());
    }
}
