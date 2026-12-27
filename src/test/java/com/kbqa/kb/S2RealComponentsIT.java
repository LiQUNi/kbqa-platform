package com.kbqa.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.*;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import com.kbqa.user.JwtUtil;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Points;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.*;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S2 真实组件证据：隔离 MySQL 8.4 + 真实 Qdrant（vector-store=qdrant，普通 Bean 图，缓存用独立 collection）。
 *
 * <p>故障注入用 Mockito spy 包住真实的 {@code qdrantVectorStore}：只改变“写入/删除”的行为，
 * 其余读写仍打到真实 Qdrant，因此证据是“真实组件 + 定向故障”，不是整段 mock。
 * 未提供 {@code -Ds2.qdrant.port} 时整类跳过（不会被记成通过）。
 */
@EnabledIfSystemProperty(named = "s2.qdrant.port", matches = ".+")
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s2-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=qdrant", "agent.storage.memory=memory",
        "agent.security.api-key=s2-real-key", "agent.security.rate-limit-per-minute=100000",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.vectorstore.qdrant.collection-name=s2_kb_chunks",
        "spring.ai.vectorstore.qdrant.initialize-schema=true",
        "agent.gateway.cache.enabled=true", "agent.gateway.cache.collection=s2_kb_cache",
        "agent.gateway.cache.similarity-threshold=0.5",
        "agent.kb.index-probe=qdrant",
        // S2 证据按 dense 口径采集；S3-C 起产品默认是 hybrid，这里显式固定回 dense 以保持 S2 判据不变
        "agent.kb.retrieval.mode=dense",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class S2RealComponentsIT {

    static final String KB_COLLECTION = "s2_kb_chunks";
    static final String CACHE_COLLECTION = "s2_kb_cache";
    static QdrantClient client;
    static QdrantVectorStore directStore;

    static {
        String port = System.getProperty("s2.qdrant.port");
        if (port != null) {
            client = new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1", Integer.parseInt(port), false).build());
            for (String collection : List.of(KB_COLLECTION, CACHE_COLLECTION)) {
                try {
                    client.deleteCollectionAsync(collection).get();
                } catch (Exception ignored) {
                }
            }
            directStore = QdrantVectorStore.builder(client, new SyntheticEmbedding())
                    .collectionName(KB_COLLECTION).initializeSchema(true).build();
            try {
                directStore.afterPropertiesSet();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    @TestConfiguration
    static class SyntheticEmbeddingConfig {
        @Bean
        @org.springframework.context.annotation.Primary
        EmbeddingModel s2SyntheticEmbedding() {
            return new SyntheticEmbedding();
        }
    }

    @DynamicPropertySource
    static void wiring(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> {
            String url = System.getProperty("s2.db.url", "jdbc:h2:mem:s2-real;DB_CLOSE_DELAY=-1");
            if (url.startsWith("jdbc:mysql") && !url.contains("?")) url = url + "?useSSL=false&allowPublicKeyRetrieval=true";
            return url;
        });
        props.add("spring.datasource.driver-class-name", () -> System.getProperty("s2.db.driver", "org.h2.Driver"));
        props.add("spring.datasource.username", () -> System.getProperty("s2.db.user", "sa"));
        props.add("spring.datasource.password", () -> System.getProperty("s2.db.password", ""));
        props.add("spring.ai.vectorstore.qdrant.host", () -> "127.0.0.1");
        props.add("spring.ai.vectorstore.qdrant.port", () -> System.getProperty("s2.qdrant.port", "6334"));
    }

    @MockitoSpyBean(name = "qdrantVectorStore")
    VectorStore vectorStore;
    @MockitoBean
    ModelGateway gateway;
    @Autowired KnowledgeBaseService kb;
    @Autowired PermissionService permissions;
    @Autowired DocumentRepository docs;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired VersionActivationService activation;
    @Autowired VersionIntentCreator intentCreator;
    @Autowired IndexJobService jobs;
    @Autowired IndexRecoveryRunner recovery;
    @Autowired IndexReconciler reconciler;
    @Autowired SemanticCache cache;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    final List<Map<String, Object>> facts = new ArrayList<>();

    @BeforeEach
    void fakeGateway() {
        reset(vectorStore);
        when(gateway.call(any())).thenReturn(new GatewayResponse(
                "合成答案 [1]", "fake-model", GatewayResponse.ROUTE_PRIMARY, false, "ESTIMATED", 1, 1, 0, 0, "kb_qa_plain", 1));
    }

    @AfterAll
    void writeEvidence() throws Exception {
        if (client != null) client.close();
        String dir = System.getProperty("s2.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s2-real-components");
        payload.put("revision", System.getProperty("s2.revision", "unknown"));
        payload.put("database", jdbc.queryForList("SELECT DATABASE() AS db, VERSION() AS serverVersion, CURRENT_USER() AS account"));
        Map<String, Object> schema = new LinkedHashMap<>();
        for (String table : List.of("kb_document", "kb_document_version", "kb_chunk", "kb_index_job")) {
            schema.put(table, jdbc.queryForList("SHOW CREATE TABLE " + table).stream()
                    .map(column -> column.values().stream().filter(Objects::nonNull).map(String::valueOf)
                            .reduce((a, b) -> b).orElse(""))
                    .toList());
        }
        payload.put("schema", schema);
        payload.put("qdrantPort", System.getProperty("s2.qdrant.port"));
        payload.put("facts", facts);
        Files.writeString(path.resolve("real-components.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(payload), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 工具

    Map<String, Object> record(String id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("db", System.getProperty("s2.db.url", "h2"));
        facts.add(row);
        return row;
    }

    String newSpace() {
        String spaceId = kb.createSpace("s2-real-" + UUID.randomUUID(), "synthetic", "private", null).getId();
        permissions.addMember(spaceId, "owner", "admin");
        return spaceId;
    }

    MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    String filler(int repeat) {
        return " 合成填充内容".repeat(repeat);
    }

    String token(String user) {
        return jwt.generateToken(user, user, "user");
    }

    long countPoints(String versionId) throws Exception {
        return client.countAsync(KB_COLLECTION, Points.Filter.newBuilder()
                .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build(), true).get();
    }

    void deletePoints(String versionId) throws Exception {
        client.deleteAsync(KB_COLLECTION, Points.Filter.newBuilder()
                .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build()).get();
    }

    // ------------------------------------------------------------------ S2-AC-02

    @Test
    @Order(1)
    void silentPartialWriteIsRejectedAndNeverActivated() throws Exception {
        Map<String, Object> row = record("S2-AC-02-partial-write");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("partial.txt", "合成政策 第一版 " + filler(80)));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        row.put("baselineVersion", v1.getVersionNo());

        doAnswer(invocation -> {
            List<org.springframework.ai.document.Document> documents = invocation.getArgument(0);
            directStore.add(documents.subList(0, Math.max(0, documents.size() - 1)));
            return null;
        }).when(vectorStore).add(anyList());

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> kb.uploadDocument(space, file("partial.txt", "合成政策 第二版 " + filler(80))));
        assertEquals(503, error.getStatusCode().value());
        reset(vectorStore);

        DocumentVersion failed = versions.findByDocumentIdOrderByVersionNoDesc(doc.getId()).get(0);
        row.put("failedVersionStatus", failed.getParseStatus());
        row.put("failedVersionActive", failed.isActive());
        row.put("failedVersionChunkCount", failed.getChunkCount());
        row.put("failedVersionIndexPoints", countPoints(failed.getId()));
        row.put("activeVersionAfterFailure", kb.getActiveVersion(doc.getId()).getVersionNo());
        assertEquals(VersionStatus.FAILED, failed.getParseStatus());
        assertFalse(failed.isActive());
        assertTrue(countPoints(failed.getId()) < failed.getChunkCount(), "故障确实造成部分写入");
        assertEquals(v1.getId(), docs.findById(doc.getId()).orElseThrow().getActiveVersionId());
        assertTrue(kb.searchChunks(space, "合成政策", 5).stream()
                .allMatch(chunk -> v1.getId().equals(chunk.getVersionId())));

        IndexReconciler.Report cleanup = kb.reconcile(space, false);
        row.put("failedProjectionAfterReconcile", countPoints(failed.getId()));
        row.put("reconcileAnomalies", cleanup.anomalies());
        assertEquals(0, countPoints(failed.getId()), "失败版本的残留投影应被清理");
        assertEquals(v1.getId(), kb.getActiveVersion(doc.getId()).getId());
    }

    @Test
    @Order(2)
    void staleWorkerCannotOverrideNewerGeneration() throws Exception {
        Map<String, Object> row = record("S2-AC-02-stale-cas");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("stale.txt", "合成政策 陈旧的 V1"));
        String v1 = kb.getActiveVersion(doc.getId()).getId();
        kb.uploadDocument(space, file("stale.txt", "合成政策 新的 V2"));
        String v2 = kb.getActiveVersion(doc.getId()).getId();
        long generation = docs.findById(doc.getId()).orElseThrow().getActiveGeneration();
        row.put("generation", generation);

        ResponseStatusException conflict = assertThrows(ResponseStatusException.class,
                () -> activation.activate(doc.getId(), v1, 1L, null));
        row.put("staleActivationStatus", conflict.getStatusCode().value());
        row.put("staleActivationReason", conflict.getReason());
        assertEquals(409, conflict.getStatusCode().value());
        assertEquals(v2, kb.getActiveVersion(doc.getId()).getId());
        assertEquals(generation, docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
    }

    @Test
    @Order(3)
    void concurrentUploadsProduceDistinctVersionsAndSingleActive() throws Exception {
        Map<String, Object> row = record("S2-AC-02-concurrency");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("concurrent.txt", "合成政策 并发 基线"));
        CountDownLatch start = new CountDownLatch(1);
        List<String> outcomes = Collections.synchronizedList(new ArrayList<>());
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < 3; i++) {
                final int index = i;
                futures.add(pool.submit(() -> {
                    start.await();
                    try {
                        kb.uploadDocument(space, file("concurrent.txt", "合成政策 并发 内容 " + index + filler(30)));
                        outcomes.add("OK-" + index);
                    } catch (Exception e) {
                        outcomes.add("FAIL-" + index + ":" + e.getClass().getSimpleName());
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) future.get(60, TimeUnit.SECONDS);
        }
        List<DocumentVersion> all = kb.getDocumentVersions(doc.getId());
        row.put("outcomes", outcomes);
        row.put("versionNos", all.stream().map(DocumentVersion::getVersionNo).toList());
        row.put("activeCount", all.stream().filter(DocumentVersion::isActive).count());
        row.put("generation", docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
        assertEquals(4, all.size(), "三次并发上传都应留下合法版本记录");
        assertEquals(List.of(4, 3, 2, 1), all.stream().map(DocumentVersion::getVersionNo).toList());
        assertEquals(1, all.stream().filter(DocumentVersion::isActive).count());
        assertEquals(4L, docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM (SELECT document_id FROM kb_document_version WHERE active=true GROUP BY document_id HAVING COUNT(*)>1) t",
                Integer.class), "不得出现同一文档多个 active 版本");
    }

    // ------------------------------------------------------------------ S2-AC-03

    @Test
    @Order(4)
    void deleteFailureLeavesOldVectorsButTheyNeverServe() throws Exception {
        Map<String, Object> row = record("S2-AC-03-delete-failure");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("stale-vectors.txt", "合成政策 旧版 需要被过滤"));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        doThrow(new IllegalStateException("synthetic delete failure"))
                .when(vectorStore).delete(any(Filter.Expression.class));
        kb.uploadDocument(space, file("stale-vectors.txt", "合成政策 新版 应当生效"));
        reset(vectorStore);
        DocumentVersion v2 = kb.getActiveVersion(doc.getId());

        row.put("oldVersionPointsStillInIndex", countPoints(v1.getId()));
        row.put("searchVersionNos", kb.searchChunks(space, "合成政策", 5).stream()
                .map(chunk -> chunk.getVersionId().equals(v1.getId()) ? 1 : 2).toList());
        assertTrue(countPoints(v1.getId()) > 0, "删除失败时旧向量确实残留");
        assertTrue(kb.searchChunks(space, "合成政策", 5).stream()
                .allMatch(chunk -> v2.getId().equals(chunk.getVersionId())), "旧版本不得进入最终上下文");
    }

    // ------------------------------------------------------------------ S2-AC-04

    @Test
    @Order(5)
    void crashRecoveryResumesIndexingWithoutDoubleActivation() throws Exception {
        Map<String, Object> row = record("S2-AC-04-recovery");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("recover.txt", "合成政策 恢复 基线"));
        long generationBefore = docs.findById(doc.getId()).orElseThrow().getActiveGeneration();

        IndexJob job = jobs.create(space, doc.getId(), "hash-" + UUID.randomUUID(), null);
        VersionIntentCreator.Prepared prepared = intentCreator.prepare(space, "recover.txt", "text/plain",
                "合成政策 恢复 目标 内容 " + filler(20), "content-hash", job.getId());
        jobs.bindVersion(job.getId(), doc.getId(), prepared.version().getId());
        row.put("interruptedStatus", versions.findById(prepared.version().getId()).orElseThrow().getParseStatus());
        row.put("interruptedIndexPoints", countPoints(prepared.version().getId()));

        IndexRecoveryRunner.RecoveryReport first = recovery.recover();
        row.put("firstRecovery", first.resumed());
        DocumentVersion resumed = versions.findById(prepared.version().getId()).orElseThrow();
        row.put("resumedStatus", resumed.getParseStatus());
        row.put("generationAfterRecovery", docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
        assertEquals(VersionStatus.INDEXED, resumed.getParseStatus());
        assertEquals(generationBefore + 1, docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
        assertEquals(resumed.getChunkCount(), countPoints(resumed.getId()));

        IndexRecoveryRunner.RecoveryReport second = recovery.recover();
        row.put("secondRecoveryResumed", second.resumed().size());
        assertEquals(0, second.resumed().size());
        assertEquals(generationBefore + 1, docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
    }

    @Test
    @Order(6)
    void rollbackRepairsMissingIndexThenActivatesAndKeepsNewWrites() throws Exception {
        Map<String, Object> row = record("S2-AC-04-rollback");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("rollback.txt", "合成政策 回滚 目标 第一版"));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        kb.uploadDocument(space, file("rollback.txt", "合成政策 回滚 来源 第二版"));
        DocumentVersion v2 = kb.getActiveVersion(doc.getId());
        deletePoints(v1.getId());
        row.put("targetPointsBefore", countPoints(v1.getId()));

        DocumentVersion rolledBack = kb.rollbackToVersion(doc.getId(), 1);
        row.put("targetStatus", rolledBack.getParseStatus());
        row.put("targetPointsAfter", countPoints(v1.getId()));
        row.put("generation", rolledBack.getGeneration());
        assertEquals(VersionStatus.INDEXED, rolledBack.getParseStatus());
        assertEquals(v1.getChunkCount(), countPoints(v1.getId()));
        assertEquals(3L, rolledBack.getGeneration());
        assertEquals(v1.getId(), kb.getActiveVersion(doc.getId()).getId());
        assertEquals(VersionStatus.INDEXED, versions.findById(v2.getId()).orElseThrow().getParseStatus(),
                "切后新写（更新的版本行）必须保留");
        assertTrue(kb.searchChunks(space, "合成政策", 5).stream()
                .allMatch(chunk -> v1.getId().equals(chunk.getVersionId())));
    }

    // ------------------------------------------------------------------ S2-AC-05

    @Test
    @Order(7)
    void reconcileDetectsMissingAndOrphansThenIsIdempotent() throws Exception {
        Map<String, Object> row = record("S2-AC-05-reconcile");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("reconcile.txt", "合成政策 对账 内容 " + filler(20)));
        DocumentVersion active = kb.getActiveVersion(doc.getId());
        List<Chunk> activeChunks = chunks.findByVersionId(active.getId());
        int expected = activeChunks.size();
        // 缺失 1 条 + 造 1 条孤儿（DB 无对应 chunk）
        directStore.delete(new Filter.Expression(Filter.ExpressionType.EQ,
                new Filter.Key("chunk_id"), new Filter.Value(activeChunks.get(0).getId())));
        directStore.add(List.of(new org.springframework.ai.document.Document("ghost text", Map.of(
                "space_id", space, "document_id", "ghost-doc", "version_id", "ghost-version", "chunk_id", "ghost-chunk"))));

        IndexReconciler.Report dry = kb.reconcile(space, true);
        row.put("dryRunMissing", dry.versions().get(0).missing());
        row.put("dryRunOrphans", dry.spaceOrphans());
        row.put("pointsAfterDryRun", countPoints(active.getId()));
        assertEquals(1, dry.versions().get(0).missing().size());
        assertEquals(List.of("ghost-chunk"), dry.spaceOrphans());
        assertEquals(expected - 1, countPoints(active.getId()), "dryRun 不得修改索引");

        IndexReconciler.Report repair = kb.reconcile(space, false);
        row.put("repairActions", repair.versions().get(0).repaired());
        row.put("removedOrphans", repair.spaceOrphansRemoved());
        assertEquals(expected, countPoints(active.getId()));
        assertEquals(List.of("ghost-chunk"), repair.spaceOrphansRemoved(), "报告的孤儿必须被实际删除");
        assertEquals(expected, chunks.findByVersionId(active.getId()).size(), "误清理有效 Chunk 必须为 0");

        IndexReconciler.Report second = kb.reconcile(space, false);
        row.put("secondRunMissing", second.versions().get(0).missing().size());
        row.put("secondRunOrphans", second.spaceOrphans().size());
        assertEquals(0, second.versions().get(0).missing().size());
        assertEquals(0, second.spaceOrphans().size());
        assertEquals(expected, countPoints(active.getId()), "二次对账不得增加重复投影");
    }

    // ------------------------------------------------------------------ S2-AC-01

    @Test
    @Order(8)
    void scoreSemanticsExposeSourceAndNeverClaimProbability() throws Exception {
        Map<String, Object> row = record("S2-AC-01-scores");
        String space = newSpace();
        kb.uploadDocument(space, file("score.txt", "合成政策 退改 手续费 规则 说明"));
        String bearer = token("owner");

        String searchBody = http.perform(get("/api/kb/spaces/" + space + "/search")
                        .param("query", "退改 手续费")
                        .header("X-API-Key", "s2-real-key").header("Authorization", "Bearer " + bearer))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> hits = json.readValue(searchBody, List.class);
        Map<String, Object> first = hits.get(0);
        row.put("searchKeys", first.keySet());
        row.put("searchScoreSource", first.get("scoreSource"));
        row.put("searchVectorScore", first.get("vectorScore"));
        row.put("searchLexicalScore", first.get("lexicalScore"));
        assertEquals("vector", first.get("scoreSource"));
        assertNotNull(first.get("vectorScore"));
        assertNull(first.get("lexicalScore"));

        String askBody = http.perform(post("/api/kb/spaces/" + space + "/ask")
                        .header("X-API-Key", "s2-real-key").header("Authorization", "Bearer " + bearer)
                        .contentType("application/json")
                        .content("{\"question\":\"退改手续费怎么算\",\"conversationId\":\"real-" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> ask = json.readValue(askBody, Map.class);
        List<Map<String, Object>> citations = (List<Map<String, Object>>) ask.get("citations");
        row.put("askConfidenceBasis", ask.get("confidenceBasis"));
        row.put("askScoreSource", ask.get("scoreSource"));
        row.put("askRetrievalScore", ask.get("retrievalScore"));
        row.put("citationScoreSource", citations.get(0).get("scoreSource"));
        assertEquals(KbQaService.CONFIDENCE_BASIS, ask.get("confidenceBasis"));
        assertEquals("vector", ask.get("scoreSource"));
        assertEquals("vector", citations.get(0).get("scoreSource"));
        assertNotNull(citations.get(0).get("score"));
    }

    // ------------------------------------------------------------------ S2-AC-06

    @Test
    @Order(9)
    void cacheScopeTracksKnowledgeRollbackPromptAndPermission() throws Exception {
        Map<String, Object> row = record("S2-AC-06-cache-scope");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("cache.txt", "合成政策 缓存 第一版 内容"));
        String question = "退改手续费怎么算？";
        String scope1 = kb.cacheScope(space, "owner");
        cache.store(space, question, "model-a", "旧知识下的答案", "kb_qa_plain", 1, scope1);
        assertTrue(awaitHit(space, question, "kb_qa_plain", 1, scope1), "同 scope 应命中");
        row.put("scope1", scope1);

        kb.uploadDocument(space, file("cache.txt", "合成政策 缓存 第二版 内容"));
        String scope2 = kb.cacheScope(space, "owner");
        row.put("scope2", scope2);
        assertNotEquals(scope1, scope2);
        assertTrue(lookup(space, question, "kb_qa_plain", 1, scope2).isEmpty());

        // 条目存在但知识版本不同 → 仍然 miss（证明是 scope 在判别，不是条目被删）
        cache.store(space, question, "model-a", "旧上下文答案-补写", "kb_qa_plain", 1, scope1);
        assertTrue(awaitHit(space, question, "kb_qa_plain", 1, scope1));
        assertTrue(lookup(space, question, "kb_qa_plain", 1, scope2).isEmpty());
        row.put("hitOldScopeWhileNewScopeMisses", true);

        // Prompt 版本变化 → miss
        assertTrue(lookup(space, question, "kb_qa_plain", 2, scope2).isEmpty());
        row.put("promptVersionIsolation", true);

        // 回滚 → generation 变化 → 新 scope 不可能命中旧条目
        kb.rollbackToVersion(doc.getId(), 1);
        String scope3 = kb.cacheScope(space, "owner");
        row.put("scope3", scope3);
        assertNotEquals(scope2, scope3);
        assertTrue(lookup(space, question, "kb_qa_plain", 1, scope3).isEmpty());

        // 权限（角色）变化 → perm scope 变化
        permissions.addMember(space, "owner", "reader");
        String scope4 = kb.cacheScope(space, "owner");
        row.put("scope4", scope4);
        assertNotEquals(scope3, scope4);
        assertTrue(lookup(space, question, "kb_qa_plain", 1, scope4).isEmpty());
        row.put("permissionScopeIsolation", true);

        // 上传/回滚触发主动失效：旧 scope 的条目应已被清掉（派生数据）
        assertTrue(lookup(space, question, "kb_qa_plain", 1, scope1).isEmpty(), "知识变更后旧条目应被主动清理");
    }

    @Test
    @Order(10)
    void cacheUnavailableFallsBackToRealtimePath() throws Exception {
        Map<String, Object> row = record("S2-AC-06-cache-unavailable");
        GatewayProperties properties = new GatewayProperties();
        properties.getCache().setCollection(CACHE_COLLECTION);
        VectorStore broken = new VectorStore() {
            public void add(List<org.springframework.ai.document.Document> documents) {
                throw new IllegalStateException("synthetic cache store down");
            }

            public void delete(List<String> ids) {
                throw new IllegalStateException("synthetic cache store down");
            }

            public void delete(Filter.Expression filterExpression) {
                throw new IllegalStateException("synthetic cache store down");
            }

            public List<org.springframework.ai.document.Document> similaritySearch(
                    org.springframework.ai.vectorstore.SearchRequest request) {
                throw new IllegalStateException("synthetic cache store down");
            }

            public List<org.springframework.ai.document.Document> similaritySearch(String query) {
                throw new IllegalStateException("synthetic cache store down");
            }
        };
        SemanticCacheService brokenCache = new SemanticCacheService(broken, properties);
        row.put("lookupResult", brokenCache.lookup("space", "问题", "model", "kb_qa_plain", 1, "scope").isPresent());
        assertTrue(brokenCache.lookup("space", "问题", "model", "kb_qa_plain", 1, "scope").isEmpty(),
                "缓存不可用必须按 miss 处理，走受校验实时路径");
        brokenCache.store("space", "问题", "model", "答案", "kb_qa_plain", 1, "scope");
        row.put("storeSwallowed", true);
    }

    @Test
    @Order(11)
    void revokedMemberLosesAccessBeforeCacheIsConsulted() throws Exception {
        Map<String, Object> row = record("S2-AC-06-revocation");
        String space = newSpace();
        kb.uploadDocument(space, file("revoke.txt", "合成政策 撤权 内容"));
        permissions.addMember(space, "reader", "reader");
        String body = "{\"question\":\"合成政策\",\"conversationId\":\"revoke-" + UUID.randomUUID() + "\"}";

        http.perform(post("/api/kb/spaces/" + space + "/ask")
                        .header("X-API-Key", "s2-real-key").header("Authorization", "Bearer " + token("reader"))
                        .contentType("application/json").content(body))
                .andExpect(status().isOk());
        permissions.removeMember(space, "reader");
        http.perform(post("/api/kb/spaces/" + space + "/ask")
                        .header("X-API-Key", "s2-real-key").header("Authorization", "Bearer " + token("reader"))
                        .contentType("application/json").content(body))
                .andExpect(status().isForbidden());
        row.put("readerBeforeRevoke", 200);
        row.put("readerAfterRevoke", 403);
    }

    // ------------------------------------------------------------------ S2-AC-04 迁移回填

    @Test
    @Order(12)
    void legacyBackfillOnRealMysqlNeverTreatsReadyAsIndexed() throws Exception {
        Map<String, Object> row = record("S2-AC-04-backfill-migration");
        String space = newSpace();
        String docId = UUID.randomUUID().toString();
        String versionId = UUID.randomUUID().toString();
        String chunkId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO kb_document (id, space_id, filename, mime_type, status, active_generation, created_at)"
                + " VALUES (?,?,?,?,?,?,NOW(6))", docId, space, "legacy-ready.txt", "text/plain", "ready", 0);
        jdbc.update("INSERT INTO kb_document_version (id, document_id, space_id, version_no, content_hash,"
                + " parse_status, active, version_generation, chunk_count, created_at)"
                + " VALUES (?,?,?,?,?,?,?,?,?,NOW(6))", versionId, docId, space, 1, "legacy-hash", "ready", true, 0, 1);
        jdbc.update("INSERT INTO kb_chunk (id, version_id, space_id, document_id, content, chunk_index, enabled, created_at)"
                + " VALUES (?,?,?,?,?,?,?,NOW(6))", chunkId, versionId, space, docId, "历史内容 未核对 需要回填", 0, true);

        row.put("searchBeforeBackfill", kb.searchChunks(space, "历史内容", 5).size());
        assertTrue(kb.searchChunks(space, "历史内容", 5).isEmpty(), "历史 ready 不得直接可服务");

        var report = new com.kbqa.kb.VersionStateBackfill(docs, versions, true).backfill();
        row.put("backfill", Map.of("mapped", report.mappedStatuses(), "pointers", report.backfilledPointers(),
                "anomalies", report.anomalies()));
        assertEquals(versionId, docs.findById(docId).orElseThrow().getActiveVersionId());
        assertEquals(1L, docs.findById(docId).orElseThrow().getActiveGeneration());
        assertEquals(VersionStatus.UNVERIFIED, versions.findById(versionId).orElseThrow().getParseStatus());
        assertTrue(kb.searchChunks(space, "历史内容", 5).isEmpty(), "回填后仍是 UNVERIFIED，必须 fail-closed");

        IndexReconciler.Report shadow = kb.reconcile(space, true);
        row.put("shadowMissing", shadow.versions().get(0).missing().size());
        row.put("pointsAfterShadow", countPoints(versionId));
        assertEquals(1, shadow.versions().get(0).missing().size());
        assertEquals(0, countPoints(versionId), "影子核对不得写索引");

        kb.reconcile(space, false);
        row.put("statusAfterApply", versions.findById(versionId).orElseThrow().getParseStatus());
        assertEquals(VersionStatus.INDEXED, versions.findById(versionId).orElseThrow().getParseStatus());
        assertEquals(1, kb.searchChunks(space, "历史内容", 5).size(), "核对通过后才可服务");
    }

    // ------------------------------------------------------------------ 缓存工具

    Optional<SemanticCache.CachedAnswer> lookup(String spaceId, String question, String promptKey,
                                                int promptVersion, String scope) {
        return cache.lookup(spaceId, question, "model-a", promptKey, promptVersion, scope);
    }

    boolean awaitHit(String spaceId, String question, String promptKey, int promptVersion, String scope) throws Exception {
        for (int i = 0; i < 12; i++) {
            Optional<SemanticCache.CachedAnswer> hit = lookup(spaceId, question, promptKey, promptVersion, scope);
            if (hit.isPresent()) return true;
            Thread.sleep(300);
        }
        return false;
    }

    static class SyntheticEmbedding implements EmbeddingModel {
        float[] vector(String text) {
            float[] values = new float[64];
            String normalized = text == null ? "" : text.replaceAll("\\s+", "");
            for (int i = 0; i < normalized.length(); i++) {
                String bigram = normalized.substring(i, Math.min(i + 2, normalized.length()));
                values[Math.floorMod(bigram.hashCode(), 64)] += 1f;
            }
            double norm = 0;
            for (float value : values) norm += value * value;
            if (norm > 0) {
                float scale = (float) (1 / Math.sqrt(norm));
                for (int i = 0; i < values.length; i++) values[i] *= scale;
            }
            return values;
        }

        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> all = new ArrayList<>();
            List<String> instructions = request.getInstructions();
            for (int i = 0; i < instructions.size(); i++) all.add(new Embedding(vector(instructions.get(i)), i));
            return new EmbeddingResponse(all);
        }

        public float[] embed(org.springframework.ai.document.Document document) {
            return vector(document.getText());
        }

        public int dimensions() {
            return 64;
        }
    }
}
