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
import org.springframework.ai.embedding.*;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.ai.vectorstore.qdrant.QdrantVectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S2-A 失败反例探针：对 HEAD 源码运行，只记录观察值，不断言“正确”。
 * 用真实隔离 MySQL + Qdrant 复核 B02/B03/B04/B08 的当前行为，作为 S2-B/C 修复后的对照。
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s2-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=memory", "agent.storage.memory=memory", "agent.security.api-key=s2-probe-key",
        "agent.security.rate-limit-per-minute=100000", "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class S2CounterexampleProbeTest {

    static QdrantClient client;
    static QdrantVectorStore realStore;
    static final String CHUNKS = "s2_probe_chunks";
    static final String CACHE = "s2_probe_cache";

    @BeforeAll
    static void components() throws Exception {
        String port = System.getProperty("s2.qdrant.port");
        if (port == null) throw new IllegalStateException("需要 -Ds2.qdrant.port=<隔离 Qdrant gRPC 端口>");
        client = new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1", Integer.parseInt(port), false).build());
        for (String collection : List.of(CHUNKS, CACHE)) {
            try { client.deleteCollectionAsync(collection).get(); } catch (Exception ignored) { }
        }
        realStore = QdrantVectorStore.builder(client, new SyntheticEmbedding()).collectionName(CHUNKS).initializeSchema(true).build();
        realStore.afterPropertiesSet();
    }

    @AfterAll
    static void close() { if (client != null) client.close(); }

    @MockitoBean(name = "inMemoryVectorStore") VectorStore vector;
    @MockitoBean ModelGateway gateway;
    @Autowired KnowledgeBaseService kb;
    @Autowired PermissionService permissions;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;

    final FaultingVectorStore faults = new FaultingVectorStore();
    final Map<String, Object> evidence = new LinkedHashMap<>();
    String space;

    @BeforeEach
    void wiring() {
        faults.delegate = realStore;
        org.mockito.Mockito.doAnswer(c -> { faults.add(c.getArgument(0)); return null; })
                .when(vector).add(org.mockito.ArgumentMatchers.anyList());
        org.mockito.Mockito.doAnswer(c -> { faults.delete(c.getArgument(0)); return null; })
                .when(vector).delete(org.mockito.ArgumentMatchers.any(Filter.Expression.class));
        when(vector.similaritySearch(org.mockito.ArgumentMatchers.<SearchRequest>any()))
                .thenAnswer(c -> realStore.similaritySearch((SearchRequest) c.getArgument(0)));
        when(gateway.call(any())).thenReturn(new GatewayResponse(
                "合成答案 [1]", "fake-model", GatewayResponse.ROUTE_PRIMARY, false, "ESTIMATED", 1, 1, 0, 0, "kb_qa_plain", 1));
        space = kb.createSpace("S2 probe space", "synthetic only", "private", null).getId();
        permissions.addMember(space, "owner", "admin");
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> {
            String url = System.getProperty("s2.db.url", "jdbc:h2:mem:s2-probe;DB_CLOSE_DELAY=-1");
            if (url.startsWith("jdbc:mysql") && !url.contains("?")) {
                url = url + "?useSSL=false&allowPublicKeyRetrieval=true";
            }
            return url;
        });
        props.add("spring.datasource.driver-class-name", () -> System.getProperty("s2.db.driver", "org.h2.Driver"));
        props.add("spring.datasource.username", () -> System.getProperty("s2.db.user", "sa"));
        props.add("spring.datasource.password", () -> System.getProperty("s2.db.password", ""));
    }

    MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    Map<String, Object> scenario(String id, String claim) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("claim", claim);
        row.put("at", java.time.Instant.now().toString());
        evidence.put(id, row);
        return row;
    }

    Map<String, Object> snapshot(String documentId, String prefix) {
        List<DocumentVersion> all = versions.findByDocumentIdOrderByVersionNoDesc(documentId);
        Map<String, Object> view = new LinkedHashMap<>();
        java.util.function.UnaryOperator<String> key = base -> prefix.isEmpty()
                ? base : prefix + Character.toUpperCase(base.charAt(0)) + base.substring(1);
        view.put(key.apply("versions"), all.stream().map(v -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("versionNo", v.getVersionNo());
            m.put("versionId", v.getId());
            m.put("status", String.valueOf(v.getParseStatus()));
            m.put("active", v.isActive());
            m.put("chunkCount", v.getChunkCount());
            return m;
        }).toList());
        view.put(key.apply("activeVersionCount"), all.stream().filter(DocumentVersion::isActive).count());
        Map<Integer, Long> enabled = new LinkedHashMap<>();
        Map<Integer, Long> points = new LinkedHashMap<>();
        for (DocumentVersion v : all) {
            enabled.put(v.getVersionNo(), chunks.findByVersionId(v.getId()).stream().filter(Chunk::isEnabled).count());
            points.put(v.getVersionNo(), countPoints(v.getId()));
        }
        view.put(key.apply("chunkEnabledByVersion"), enabled);
        view.put(key.apply("indexPointsByVersion"), points);
        view.put(key.apply("searchVersions"), kb.searchChunks(space, "合成政策", 5).stream()
                .map(c -> versionNoOf(c.getVersionId())).toList());
        return view;
    }

    Map<String, Object> snapshot(String documentId) {
        return snapshot(documentId, "");
    }

    long countPoints(String versionId) {
        try {
            return client.countAsync(CHUNKS, Points.Filter.newBuilder()
                    .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build(), true).get();
        } catch (Exception e) {
            return -1;
        }
    }

    int versionNoOf(String versionId) {
        return versions.findById(versionId).map(DocumentVersion::getVersionNo).orElse(-1);
    }

    void deletePointsOf(String versionId) throws Exception {
        client.deleteAsync(CHUNKS, Points.Filter.newBuilder()
                .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build()).get();
    }

    @Test
    @Order(1)
    void b02IndexFailureStillActivatesNewVersion() throws Exception {
        Map<String, Object> row = scenario("B02-index-failure-activation",
                "期望：索引写入失败时不出现新的活动版本。断言：失败后活动版本仍是 V1，且新版本不处于可用状态");
        Document doc = kb.uploadDocument(space, file("s2-policy.txt", "合成政策 第一版 退改 规则 说明"));
        faults.failAdd = true;
        String outcome;
        try {
            kb.uploadDocument(space, file("s2-policy.txt", "合成政策 第二版 退改 规则 变更"));
            outcome = "NO_EXCEPTION";
        } catch (ResponseStatusException e) {
            outcome = "HTTP_" + e.getStatusCode().value();
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName();
        }
        faults.failAdd = false;
        row.put("uploadOutcome", outcome);
        row.put("documentStatus", kb.listDocuments(space).get(0).getStatus());
        Map<String, Object> view = snapshot(doc.getId());
        row.putAll(view);
        List<Map<String, Object>> list = (List<Map<String, Object>>) view.get("versions");
        boolean newestIsActiveReady = list.size() > 1 && "ready".equals(list.get(0).get("status"))
                && Boolean.TRUE.equals(list.get(0).get("active"));
        row.put("variant", "异常向上抛出：当前实现在索引抛错时整事务回滚，新版本行不落库");
        row.put("invariantBroken", newestIsActiveReady);
        row.put("observed", "失败后仅剩 V1（active/ready），索引点=1；本路径未复现“失败版本激活”");
    }

    @Test
    @Order(2)
    void b02bSilentPartialIndexActivatesUnverifiedVersion() throws Exception {
        Map<String, Object> row = scenario("B02b-silent-partial-index",
                "期望：索引计数/ID 校验不通过不得激活。断言：chunkCount 与索引点数一致才允许 ready/active");
        Document doc = kb.uploadDocument(space, file("s2-partial.txt", "合成政策 第一版 用于建立活动基线 内容 说明 文本"));
        String v2Content = "合成政策 第二版 长文本 用于产生多个分块 " + "重复填充内容 ".repeat(160);
        faults.keepOnlyFirst = true;
        String outcome;
        try {
            kb.uploadDocument(space, file("s2-partial.txt", v2Content));
            outcome = "NO_EXCEPTION";
        } catch (ResponseStatusException e) {
            outcome = "HTTP_" + e.getStatusCode().value();
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName();
        }
        faults.keepOnlyFirst = false;
        row.put("uploadOutcome", outcome);
        row.put("documentStatus", kb.listDocuments(space).get(0).getStatus());
        Map<String, Object> view = snapshot(doc.getId());
        row.putAll(view);
        List<Map<String, Object>> list = (List<Map<String, Object>>) view.get("versions");
        Map<String, Object> newest = list.get(0);
        long points = ((Number) ((Map<?, ?>) view.get("indexPointsByVersion")).get(newest.get("versionNo"))).longValue();
        row.put("newestVersionNo", newest.get("versionNo"));
        row.put("newestStatus", newest.get("status"));
        row.put("newestActive", newest.get("active"));
        row.put("newestChunkCount", newest.get("chunkCount"));
        row.put("newestIndexPoints", points);
        row.put("invariantBroken", "ready".equals(newest.get("status"))
                && Boolean.TRUE.equals(newest.get("active"))
                && points < ((Number) newest.get("chunkCount")).longValue());
    }

    @Test
    @Order(3)
    void b03PartialWriteOrphans() throws Exception {
        Map<String, Object> row = scenario("B03-partial-write-orphans",
                "期望：写入后丢确认的孤儿向量不可服务。断言：DB 无对应 chunk 的向量不进入检索结果");
        Document doc = kb.uploadDocument(space, file("s2-orphan.txt", "合成政策 原始 内容 之一"));
        faults.addThenThrow = true;
        String outcome;
        try {
            kb.uploadDocument(space, file("s2-orphan.txt", "合成政策 孤儿 内容 之二"));
            outcome = "NO_EXCEPTION";
        } catch (ResponseStatusException e) {
            outcome = "HTTP_" + e.getStatusCode().value();
        } catch (Exception e) {
            outcome = e.getClass().getSimpleName();
        }
        faults.addThenThrow = false;
        row.put("uploadOutcome", outcome);
        Map<String, Object> view = snapshot(doc.getId());
        row.putAll(view);
        List<Map<String, Object>> list = (List<Map<String, Object>>) view.get("versions");
        String newestId = (String) list.get(0).get("versionId");
        row.put("orphanPointsOfNewestVersion", countPoints(newestId));
        row.put("newestVersionChunksInDb", chunks.findByVersionId(newestId).size());
    }

    @Test
    @Order(4)
    void b03DeleteFailureKeepsOldVectorsIndexed() throws Exception {
        Map<String, Object> row = scenario("B03-delete-failure-old-vectors",
                "期望：删除旧向量失败时旧版本仍不得进入最终上下文。断言：search 只返回当前活动版本");
        Document doc = kb.uploadDocument(space, file("s2-stale.txt", "合成政策 旧版 内容 保留"));
        String v1 = versions.findByDocumentIdOrderByVersionNoDesc(doc.getId()).get(0).getId();
        faults.failDelete = true;
        kb.uploadDocument(space, file("s2-stale.txt", "合成政策 新版 内容 替换"));
        faults.failDelete = false;
        Map<String, Object> view = snapshot(doc.getId());
        row.putAll(view);
        row.put("oldVersionPointsStillIndexed", countPoints(v1));
        row.put("oldVersionLeakedInSearch", ((List<?>) view.get("searchVersions")).contains(1));
    }

    @Test
    @Order(5)
    void b03RollbackWithoutCompleteIndex() throws Exception {
        Map<String, Object> row = scenario("B03-rollback-incomplete-index",
                "期望：回滚目标索引缺失先补齐，补齐失败则保持原活动版本。断言：失败后活动版本不变");
        Document doc = kb.uploadDocument(space, file("s2-rollback.txt", "合成政策 回滚目标 第一版"));
        String v1 = versions.findByDocumentIdOrderByVersionNoDesc(doc.getId()).get(0).getId();
        kb.uploadDocument(space, file("s2-rollback.txt", "合成政策 回滚来源 第二版"));
        deletePointsOf(v1);
        faults.failAdd = true;
        String outcome;
        try { kb.rollbackToVersion(doc.getId(), 1); outcome = "NO_EXCEPTION"; }
        catch (ResponseStatusException e) { outcome = "HTTP_" + e.getStatusCode().value(); }
        catch (Exception e) { outcome = e.getClass().getSimpleName(); }
        faults.failAdd = false;
        row.put("rollbackWithMissingIndexAndFailingAdd", outcome);
        row.putAll(snapshot(doc.getId(), "afterFailedRollback"));
        row.put("targetPointsAfterFailedRepair", countPoints(v1));
        String second;
        try { kb.rollbackToVersion(doc.getId(), 1); second = "OK"; }
        catch (Exception e) { second = e.getClass().getSimpleName(); }
        row.put("rollbackAfterRepairAllowed", second);
        row.put("targetPointsAfterRollback", countPoints(v1));
        row.putAll(snapshot(doc.getId(), "afterSuccessfulRollback"));
    }

    @Test
    @Order(6)
    void b04ScoreSemanticsAndUiFields() throws Exception {
        Map<String, Object> row = scenario("B04-score-semantics",
                "期望：向量原始分/词项分分列可追踪，confidence 不表示答案概率。断言：响应含 scoreSource/retrievalScore");
        kb.uploadDocument(space, file("s2-score.txt", "合成政策 退改 手续费 规则 说明 文本"));
        String token = jwt.generateToken("owner", "owner", "user");
        String searchBody = http.perform(get("/api/kb/spaces/" + space + "/search")
                        .param("query", "退改 手续费")
                        .header("X-API-Key", "s2-probe-key").header("Authorization", "Bearer " + token))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> hits = json.readValue(searchBody, List.class);
        row.put("searchResponseKeys", hits.isEmpty() ? List.of() : new ArrayList<>(hits.get(0).keySet()));
        row.put("searchHasAnyScoreField", !hits.isEmpty() && hits.get(0).keySet().stream()
                .anyMatch(k -> k.toLowerCase().contains("score")));

        String askBody = http.perform(post("/api/kb/spaces/" + space + "/ask")
                        .header("X-API-Key", "s2-probe-key").header("Authorization", "Bearer " + token)
                        .contentType("application/json")
                        .content("{\"question\":\"退改手续费怎么算\",\"conversationId\":\"probe-" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        Map<String, Object> ask = json.readValue(askBody, Map.class);
        row.put("askResponseKeys", new ArrayList<>(ask.keySet()));
        row.put("confidence", ask.get("confidence"));
        row.put("topScore", ask.get("topScore"));
        List<Map<String, Object>> citations = (List<Map<String, Object>>) ask.get("citations");
        row.put("citationKeys", citations == null || citations.isEmpty() ? List.of() : new ArrayList<>(citations.get(0).keySet()));
        row.put("citationScores", citations == null ? List.of() : citations.stream().map(c -> c.get("score")).toList());
        row.put("hasScoreSourceField", ask.containsKey("scoreSource") || ask.containsKey("retrievalScore"));
        row.put("note", "topScore 由 KbQaService.scoreSimilarity 计算：问题与 chunk 的词项重合度，不是向量分数，也不是答案概率");
    }

    @Test
    @Order(7)
    void b08CacheIgnoresKnowledgeVersion() throws Exception {
        Map<String, Object> row = scenario("B08-cache-scope",
                "期望：知识切换/Prompt/权限变化后旧缓存不得命中。断言：lookup 入参含知识版本与权限因子");
        GatewayProperties properties = new GatewayProperties();
        properties.getCache().setCollection(CACHE);
        properties.getCache().setSimilarityThreshold(0.5);
        properties.getCache().setTtlHours(24);
        QdrantVectorStore cacheStore = QdrantVectorStore.builder(client, new SyntheticEmbedding())
                .collectionName(CACHE).initializeSchema(true).build();
        cacheStore.afterPropertiesSet();
        SemanticCacheService cache = new SemanticCacheService(cacheStore, properties);
        String question = "退改手续费怎么算？";
        cache.store(space, question, "model-a", "旧知识下的答案", "kb_qa_plain", 1);
        Optional<SemanticCache.CachedAnswer> before = Optional.empty();
        for (int i = 0; i < 10 && before.isEmpty(); i++) { Thread.sleep(400); before = cache.lookup(space, question, "model-a"); }
        row.put("hitBeforeKnowledgeChange", before.isPresent());
        kb.uploadDocument(space, file("s2-cache.txt", "合成政策 缓存 版本切换 第二版 内容"));
        Optional<SemanticCache.CachedAnswer> after = Optional.empty();
        for (int i = 0; i < 10 && after.isEmpty(); i++) { Thread.sleep(400); after = cache.lookup(space, question, "model-a"); }
        row.put("hitAfterKnowledgeChange", after.isPresent());
        row.put("answerAfterKnowledgeChange", after.map(SemanticCache.CachedAnswer::answer).orElse(null));
        var raw = cacheStore.similaritySearch(SearchRequest.builder().query(question).topK(1)
                .similarityThreshold(0.0).build());
        row.put("cacheMetadataKeys", raw.isEmpty() ? List.of() : new ArrayList<>(raw.get(0).getMetadata().keySet()));
        row.put("lookupSignature", "lookup(spaceId, question, modelId)：无知识版本、无权限、无 Prompt 请求值");
    }

    @AfterAll
    void writeEvidence() throws Exception {
        String dir = System.getProperty("s2.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s2-a-counterexample-probe");
        payload.put("sourceRevision", System.getProperty("s2.revision", "unknown"));
        payload.put("components", Map.of(
                "database", System.getProperty("s2.db.url", "?"),
                "qdrantPort", System.getProperty("s2.qdrant.port", "?")
        ));
        payload.put("scenarios", evidence);
        Files.writeString(path.resolve("counterexamples-before.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(payload), StandardCharsets.UTF_8);
    }

    /** 真实 Qdrant + 可控故障：只在隔离环境复现反例，不改业务代码。 */
    static final class FaultingVectorStore {
        VectorStore delegate;
        boolean failAdd;
        boolean addThenThrow;
        boolean failDelete;
        boolean keepOnlyFirst;

        void add(List<org.springframework.ai.document.Document> documents) {
            if (failAdd) throw new IllegalStateException("synthetic add failure");
            List<org.springframework.ai.document.Document> batch = keepOnlyFirst && documents.size() > 1
                    ? documents.subList(0, 1) : documents;
            delegate.add(batch);
            if (addThenThrow) { addThenThrow = false; throw new IllegalStateException("synthetic lost acknowledgement"); }
        }

        void delete(Filter.Expression expression) {
            if (failDelete) throw new IllegalStateException("synthetic delete failure");
            delegate.delete(expression);
        }
    }

    static class SyntheticEmbedding implements EmbeddingModel {
        float[] vector(String text) {
            float[] v = new float[64];
            String normalized = text == null ? "" : text.replaceAll("\\s+", "");
            for (int i = 0; i < normalized.length(); i++) {
                String bigram = normalized.substring(i, Math.min(i + 2, normalized.length()));
                v[Math.floorMod(bigram.hashCode(), 64)] += 1f;
            }
            double norm = 0;
            for (float value : v) norm += value * value;
            if (norm > 0) { float scale = (float) (1 / Math.sqrt(norm)); for (int i = 0; i < v.length; i++) v[i] *= scale; }
            return v;
        }

        public EmbeddingResponse call(EmbeddingRequest request) {
            List<Embedding> all = new ArrayList<>();
            List<String> instructions = request.getInstructions();
            for (int i = 0; i < instructions.size(); i++) all.add(new Embedding(vector(instructions.get(i)), i));
            return new EmbeddingResponse(all);
        }

        public float[] embed(org.springframework.ai.document.Document document) { return vector(document.getText()); }
        public int dimensions() { return 64; }
    }
}
