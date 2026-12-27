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
        ObjectProvider<com.kbqa.gateway.SemanticCache> cacheProvider = mock(ObjectProvider.class);

        ChunkEligibility eligibility = new ChunkEligibility(docRepo, versionRepo);
        kbService = new KnowledgeBaseService(spaceRepo, docRepo, versionRepo, chunkRepo, vectorStore,
                indexStore, jobs, intentCreator, activation, reconciler, mock(KnowledgeScopeService.class),
                cacheProvider, eligibility, new com.kbqa.kb.retrieval.Bm25Retriever(chunkRepo, eligibility), "dense");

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
