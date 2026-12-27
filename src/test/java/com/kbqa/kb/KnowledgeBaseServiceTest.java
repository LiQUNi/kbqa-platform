package com.kbqa.kb;

import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 单元级：只验证编排与失败语义（不证明基础设施行为，真实组件证据见 S2 集成测试）。
 */
class KnowledgeBaseServiceTest {

    private KnowledgeBaseService kbService;
    private KnowledgeSpaceRepository spaceRepo;
    private DocumentRepository docRepo;
    private DocumentVersionRepository versionRepo;
    private ChunkRepository chunkRepo;
    private VectorStore vectorStore;
    private VersionIndexStore indexStore;
    private IndexJobService jobs;
    private VersionIntentCreator intentCreator;
    private VersionActivationService activation;
    private IndexReconciler reconciler;
    private ChunkEligibility eligibility;
    private com.kbqa.kb.retrieval.Bm25Retriever bm25Retriever;
    private com.kbqa.kb.retrieval.Reranker reranker;
    private ObjectProvider<com.kbqa.gateway.SemanticCache> cacheProvider;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        spaceRepo = mock(KnowledgeSpaceRepository.class);
        docRepo = mock(DocumentRepository.class);
        versionRepo = mock(DocumentVersionRepository.class);
        chunkRepo = mock(ChunkRepository.class);
        vectorStore = mock(VectorStore.class);
        indexStore = mock(VersionIndexStore.class);
        jobs = mock(IndexJobService.class);
        intentCreator = mock(VersionIntentCreator.class);
        activation = mock(VersionActivationService.class);
        reconciler = mock(IndexReconciler.class);
        cacheProvider = mock(ObjectProvider.class);
        eligibility = new ChunkEligibility(docRepo, versionRepo);
        bm25Retriever = mock(com.kbqa.kb.retrieval.Bm25Retriever.class);
        reranker = new com.kbqa.kb.retrieval.LocalLexicalReranker();

        kbService = service("dense", "off");

        when(spaceRepo.save(any(KnowledgeSpace.class))).thenAnswer(inv -> {
            KnowledgeSpace space = inv.getArgument(0);
            ReflectionTestUtils.setField(space, "id", "space-001");
            return space;
        });
        when(docRepo.save(any(Document.class))).thenAnswer(inv -> {
            Document document = inv.getArgument(0);
            if (document.getId() == null) ReflectionTestUtils.setField(document, "id", "doc-001");
            return document;
        });
        when(versionRepo.save(any(DocumentVersion.class))).thenAnswer(inv -> {
            DocumentVersion version = inv.getArgument(0);
            if (version.getId() == null) ReflectionTestUtils.setField(version, "id", "ver-001");
            return version;
        });
        when(chunkRepo.saveAll(anyList())).thenAnswer(inv -> {
            List<Chunk> values = inv.getArgument(0);
            values.forEach(chunk -> {
                if (chunk.getId() == null) chunk.setId(java.util.UUID.randomUUID().toString());
            });
            return values;
        });
        when(indexStore.verify(anyString(), anyList()))
                .thenReturn(new VersionIndexStore.Verification(VersionIndexStore.RESULT_STRICT_OK, 1, 1, Set.of(), Set.of()));
    }

    @Test
    void createSpace() {
        KnowledgeSpace space = kbService.createSpace("Test Space", "desc", "team", null);
        assertNotNull(space);
        assertEquals("Test Space", space.getName());
        assertEquals("team", space.getVisibility());
    }

    @Test
    void createSpaceEmptyNameFails() {
        assertThrows(IllegalArgumentException.class, () -> kbService.createSpace("", "desc", "team", null));
    }

    @Test
    void uploadEmptyFileFails() {
        MockMultipartFile file = new MockMultipartFile("file", "empty.txt", "text/plain", new byte[0]);
        assertThrows(IllegalArgumentException.class, () -> kbService.uploadDocument("space-001", file));
    }

    @Test
    void uploadCommitsIntentThenIndexesThenActivates() throws IOException {
        IndexJob job = new IndexJob("space-001", null, "hash", null);
        job.setId("job-001");
        when(jobs.create(any(), any(), any(), any())).thenReturn(job);
        Document document = new Document("space-001", "policy.txt", "text/plain");
        document.setId("doc-001");
        DocumentVersion version = new DocumentVersion("doc-001", "space-001", 1);
        version.setId("ver-001");
        version.setChunkCount(1);
        version.setParseStatus(VersionStatus.EMBEDDING);
        Chunk chunk = new Chunk("ver-001", "space-001", "doc-001", "合成内容", 0);
        chunk.setId("chunk-001");
        when(intentCreator.prepare(any(), any(), any(), any(com.kbqa.kb.ExtractedText.class), any(), any()))
                .thenReturn(new VersionIntentCreator.Prepared(document, version, List.of(chunk), 0L, 0));
        when(versionRepo.findByDocumentIdOrderByVersionNoDesc("doc-001")).thenReturn(List.of(version));
        when(docRepo.findById("doc-001")).thenReturn(Optional.of(document));
        when(versionRepo.findById("ver-001")).thenReturn(Optional.of(version));

        KnowledgeBaseService.UploadOutcome outcome = kbService.upload("space-001",
                new MockMultipartFile("file", "policy.txt", "text/plain", "合成内容".getBytes()), null);

        assertEquals("doc-001", outcome.document().getId());
        assertFalse(outcome.replayed());
        verify(indexStore).write(anyList());
        verify(intentCreator).markIndexed("ver-001");
        verify(activation).activate(eq("doc-001"), eq("ver-001"), eq(0L), isNull());
        verify(jobs).markSucceeded("job-001");
    }

    @Test
    void indexVerificationFailureMarksJobFailedAndKeepsActiveVersion() throws IOException {
        IndexJob job = new IndexJob("space-001", null, "hash", null);
        job.setId("job-001");
        when(jobs.create(any(), any(), any(), any())).thenReturn(job);
        Document document = new Document("space-001", "policy.txt", "text/plain");
        document.setId("doc-001");
        DocumentVersion version = new DocumentVersion("doc-001", "space-001", 2);
        version.setId("ver-002");
        version.setChunkCount(2);
        version.setParseStatus(VersionStatus.EMBEDDING);
        Chunk chunk = new Chunk("ver-002", "space-001", "doc-001", "合成内容", 0);
        chunk.setId("chunk-002");
        when(intentCreator.prepare(any(), any(), any(), any(com.kbqa.kb.ExtractedText.class), any(), any()))
                .thenReturn(new VersionIntentCreator.Prepared(document, version, List.of(chunk), 0L, 1));
        when(indexStore.verify(anyString(), anyList()))
                .thenReturn(new VersionIndexStore.Verification(VersionIndexStore.RESULT_STRICT_FAIL, 2, 1,
                        Set.of("chunk-002"), Set.of()));
        when(docRepo.findById("doc-001")).thenReturn(Optional.of(document));
        when(versionRepo.findById("ver-001")).thenReturn(Optional.of(new DocumentVersion("doc-001", "space-001", 1)));

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> kbService.upload("space-001",
                new MockMultipartFile("file", "policy.txt", "text/plain", "合成内容".getBytes()), null));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, error.getStatusCode());
        verify(activation, never()).activate(any(), any(), anyLong(), any());
        verify(jobs).markFailed(eq("job-001"), contains("503"));
        verify(intentCreator).markFailed(eq("doc-001"), eq("ver-002"), any());
    }

    @Test
    void idempotentReplayReturnsSameResultWithoutNewVersion() throws IOException {
        IndexJob job = new IndexJob("space-001", null, "hash", "key-1");
        job.setId("job-001");
        when(jobs.create(any(), any(), any(), any())).thenReturn(job);
        Document document = new Document("space-001", "policy.txt", "text/plain");
        document.setId("doc-001");
        DocumentVersion version = new DocumentVersion("doc-001", "space-001", 1);
        version.setId("ver-001");
        version.setChunkCount(1);
        version.setParseStatus(VersionStatus.EMBEDDING);
        Chunk chunk = new Chunk("ver-001", "space-001", "doc-001", "合成内容", 0);
        chunk.setId("chunk-001");
        when(intentCreator.prepare(any(), any(), any(), any(com.kbqa.kb.ExtractedText.class), any(), any()))
                .thenReturn(new VersionIntentCreator.Prepared(document, version, List.of(chunk), 0L, 0));
        when(versionRepo.findByDocumentIdOrderByVersionNoDesc("doc-001")).thenReturn(List.of(version));
        when(docRepo.findById("doc-001")).thenReturn(Optional.of(document));
        when(versionRepo.findById("ver-001")).thenReturn(Optional.of(version));

        MockMultipartFile file = new MockMultipartFile("file", "policy.txt", "text/plain", "合成内容".getBytes());
        KnowledgeBaseService.UploadOutcome first = kbService.upload("space-001", file, null);
        assertFalse(first.replayed());

        org.mockito.ArgumentCaptor<String> hashCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(jobs).create(eq("space-001"), isNull(), hashCaptor.capture(), isNull());
        job.setInputHash(hashCaptor.getValue());
        job.setDocumentId("doc-001");
        job.setVersionId("ver-001");
        job.setStatus(IndexJob.SUCCEEDED);
        when(jobs.findByIdempotencyKey("key-1")).thenReturn(Optional.of(job));

        clearInvocations(intentCreator, activation);
        KnowledgeBaseService.UploadOutcome replay = kbService.upload("space-001",
                new MockMultipartFile("file", "policy.txt", "text/plain", "合成内容".getBytes()), "key-1");
        assertTrue(replay.replayed());
        assertEquals("ver-001", replay.version().getId());
        verify(intentCreator, never()).prepare(any(), any(), any(), any(com.kbqa.kb.ExtractedText.class), any(), any());
        verify(activation, never()).activate(any(), any(), anyLong(), any());
    }

    @Test
    void idempotencyKeyWithDifferentInputConflicts() throws IOException {
        IndexJob job = new IndexJob("space-001", "doc-001", "other-hash", "key-1");
        job.setId("job-001");
        job.setStatus(IndexJob.SUCCEEDED);
        when(jobs.findByIdempotencyKey("key-1")).thenReturn(Optional.of(job));

        ResponseStatusException error = assertThrows(ResponseStatusException.class, () -> kbService.upload("space-001",
                new MockMultipartFile("file", "policy.txt", "text/plain", "完全不同的内容".getBytes()), "key-1"));
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
    }

    @Test
    void retrieveKeepsVectorScoreSourceAndFallsBackToDatabase() {
        org.springframework.ai.document.Document hit = mock(org.springframework.ai.document.Document.class);
        when(hit.getMetadata()).thenReturn(new java.util.HashMap<>(Map.of(
                "space_id", "space-001", "document_id", "doc-001", "version_id", "ver-001", "chunk_id", "chunk-001")));
        when(hit.getScore()).thenReturn(0.83);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hit));
        Chunk canonical = new Chunk("ver-001", "space-001", "doc-001", "Java threads", 0);
        canonical.setId("chunk-001");
        when(chunkRepo.findById("chunk-001")).thenReturn(Optional.of(canonical));
        current(canonical);

        List<RetrievedChunk> results = kbService.retrieve("space-001", "Java threads", 5);
        assertEquals(1, results.size());
        assertEquals(RetrievedChunk.SOURCE_VECTOR, results.get(0).source());
        assertEquals(0.83, results.get(0).vectorScore());
        assertNull(results.get(0).lexicalScore());

        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of());
        when(chunkRepo.findBySpaceIdAndEnabledTrue("space-001")).thenReturn(List.of(canonical));
        List<RetrievedChunk> fallback = kbService.retrieve("space-001", "Java threads", 5);
        assertEquals(1, fallback.size());
        assertEquals(RetrievedChunk.SOURCE_DATABASE, fallback.get(0).source());
        assertNull(fallback.get(0).vectorScore());
        assertNotNull(fallback.get(0).lexicalScore());
    }

    // ------------------------------------------------------------------ S3-B：融合与重排

    @Test
    void hybridFusesDenseAndBm25WithRrfRanks() {
        Chunk a = chunk("chunk-a", "退款 时限 72 小时");
        Chunk b = chunk("chunk-b", "退款 需要 申请");
        Chunk c = chunk("chunk-c", "行李 破损 申报 时限");
        for (Chunk chunk : List.of(a, b, c)) {
            current(chunk);
            when(chunkRepo.findById(chunk.getId())).thenReturn(Optional.of(chunk));
        }
        org.springframework.ai.document.Document hitA = vectorHit(a, 0.9);
        org.springframework.ai.document.Document hitB = vectorHit(b, 0.8);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hitA, hitB));
        when(bm25Retriever.search("space-001", "退款 时限", 20))
                .thenReturn(new com.kbqa.kb.retrieval.Bm25Retriever.Result(
                        List.of(RetrievedChunk.fromBm25(b, 3.2), RetrievedChunk.fromBm25(c, 2.1)),
                        com.kbqa.kb.retrieval.Bm25Retriever.STATUS_OK));

        List<RetrievedChunk> hits = kbService.retrieve("space-001", "退款 时限", 3, "hybrid");

        // b 两路都命中 → 1/62+1/61；a 仅 dense 第 1 → 1/61；c 仅 bm25 第 2 → 1/62
        assertEquals(List.of("chunk-b", "chunk-a", "chunk-c"),
                hits.stream().map(hit -> hit.chunk().getId()).toList());
        assertEquals(List.of(1, 2, 3), hits.stream().map(RetrievedChunk::rrfRank).toList());
        assertTrue(hits.stream().allMatch(hit -> RetrievedChunk.SOURCE_HYBRID.equals(hit.source())));
        assertEquals(0.8, hits.get(0).vectorScore());
        assertEquals(3.2, hits.get(0).bm25Score());
        assertEquals(0.9, hits.get(1).vectorScore());
        assertNull(hits.get(1).bm25Score());
        assertNull(hits.get(2).vectorScore());
        assertEquals(2.1, hits.get(2).bm25Score());
    }

    @Test
    void hybridDegradesToDenseWhenBm25Unavailable() {
        Chunk a = chunk("chunk-a", "退款 时限 72 小时");
        current(a);
        when(chunkRepo.findById("chunk-a")).thenReturn(Optional.of(a));
        org.springframework.ai.document.Document hitA = vectorHit(a, 0.9);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hitA));
        when(bm25Retriever.search("space-001", "退款", 20))
                .thenReturn(new com.kbqa.kb.retrieval.Bm25Retriever.Result(
                        List.of(), com.kbqa.kb.retrieval.Bm25Retriever.STATUS_UNAVAILABLE));

        List<RetrievedChunk> hits = kbService.retrieve("space-001", "退款", 5, "hybrid");

        assertEquals(1, hits.size());
        assertEquals(RetrievedChunk.SOURCE_VECTOR, hits.get(0).source());
        assertNull(hits.get(0).rrfRank());
    }

    @Test
    void bm25ModeDegradesToDenseWhenUnavailable() {
        Chunk a = chunk("chunk-a", "退款 时限 72 小时");
        current(a);
        when(chunkRepo.findById("chunk-a")).thenReturn(Optional.of(a));
        when(bm25Retriever.search("space-001", "退款", 5))
                .thenReturn(new com.kbqa.kb.retrieval.Bm25Retriever.Result(
                        List.of(), com.kbqa.kb.retrieval.Bm25Retriever.STATUS_DISABLED_SCALE));
        org.springframework.ai.document.Document hitA = vectorHit(a, 0.7);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hitA));

        List<RetrievedChunk> hits = kbService.retrieve("space-001", "退款", 5, "bm25");

        assertEquals(1, hits.size());
        assertEquals(RetrievedChunk.SOURCE_VECTOR, hits.get(0).source());
    }

    @Test
    void rerankLocalReordersAndMarksScore() {
        Chunk weak = chunk("chunk-weak", "行李 破损 申报");
        Chunk strong = chunk("chunk-strong", "退款 时限 72 小时");
        for (Chunk chunk : List.of(weak, strong)) {
            current(chunk);
            when(chunkRepo.findById(chunk.getId())).thenReturn(Optional.of(chunk));
        }
        org.springframework.ai.document.Document hitWeak = vectorHit(weak, 0.9);
        org.springframework.ai.document.Document hitStrong = vectorHit(strong, 0.8);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hitWeak, hitStrong));
        KnowledgeBaseService withRerank = service("dense", "local");

        List<RetrievedChunk> hits = withRerank.retrieve("space-001", "退款 时限", 1, "dense", "local");

        assertEquals(1, hits.size());
        assertEquals("chunk-strong", hits.get(0).chunk().getId());
        assertNotNull(hits.get(0).rerankScore());
        assertEquals(hits.get(0).rerankScore(), hits.get(0).primaryScore());
    }

    @Test
    void rerankCannotAddChunksOutsideCandidates() {
        Chunk a = chunk("chunk-a", "退款 时限 72 小时");
        current(a);
        when(chunkRepo.findById("chunk-a")).thenReturn(Optional.of(a));
        org.springframework.ai.document.Document hitA = vectorHit(a, 0.9);
        when(vectorStore.similaritySearch(any(org.springframework.ai.vectorstore.SearchRequest.class)))
                .thenReturn(List.of(hitA));
        com.kbqa.kb.retrieval.Reranker expanding = new com.kbqa.kb.retrieval.Reranker() {
            @Override
            public String modelId() {
                return "test-expanding";
            }

            @Override
            public Result rerank(String query, List<RetrievedChunk> candidates) {
                List<RetrievedChunk> out = new java.util.ArrayList<>(candidates);
                out.add(RetrievedChunk.fromVector(chunk("chunk-evil", "越权内容"), 0.99));
                return new Result(out, "test-expanding", 0L, null, List.of());
            }
        };
        KnowledgeBaseService guarded = service("dense", "local", expanding);

        List<RetrievedChunk> hits = guarded.retrieve("space-001", "退款", 5, "dense", "local");

        assertEquals(List.of("chunk-a"), hits.stream().map(hit -> hit.chunk().getId()).toList());
    }

    @Test
    void unknownRetrievalOrRerankModeFailsFast() {
        assertThrows(IllegalStateException.class, () -> KnowledgeBaseService.normalizeMode("bogus"));
        assertThrows(IllegalStateException.class, () -> KnowledgeBaseService.normalizeRerank("bogus"));
    }

    private KnowledgeBaseService service(String mode, String rerank) {
        return service(mode, rerank, reranker);
    }

    private KnowledgeBaseService service(String mode, String rerank, com.kbqa.kb.retrieval.Reranker selected) {
        return new KnowledgeBaseService(spaceRepo, docRepo, versionRepo, chunkRepo, vectorStore,
                indexStore, jobs, intentCreator, activation, reconciler, mock(KnowledgeScopeService.class),
                cacheProvider, eligibility, bm25Retriever, selected, mode, rerank);
    }

    private Chunk chunk(String id, String content) {
        Chunk chunk = new Chunk("ver-001", "space-001", "doc-001", content, 0);
        chunk.setId(id);
        return chunk;
    }

    private org.springframework.ai.document.Document vectorHit(Chunk chunk, double score) {
        org.springframework.ai.document.Document hit = mock(org.springframework.ai.document.Document.class);
        when(hit.getMetadata()).thenReturn(new java.util.HashMap<>(Map.of(
                "space_id", chunk.getSpaceId(), "document_id", chunk.getDocumentId(),
                "version_id", chunk.getVersionId(), "chunk_id", chunk.getId())));
        when(hit.getScore()).thenReturn(score);
        return hit;
    }

    private void current(Chunk chunk) {
        Document document = new Document(chunk.getSpaceId(), "test.txt", "text/plain");
        document.setId(chunk.getDocumentId());
        document.setActiveVersionId(chunk.getVersionId());
        when(docRepo.findById(document.getId())).thenReturn(Optional.of(document));
        DocumentVersion version = new DocumentVersion(document.getId(), document.getSpaceId(), 1);
        version.setId(chunk.getVersionId());
        version.setParseStatus(VersionStatus.INDEXED);
        version.setActive(true);
        when(versionRepo.findById(version.getId())).thenReturn(Optional.of(version));
        when(versionRepo.findByDocumentIdAndActiveTrue(document.getId())).thenReturn(Optional.of(version));
        when(versionRepo.countByDocumentIdAndActiveTrue(document.getId())).thenReturn(1L);
    }
}
