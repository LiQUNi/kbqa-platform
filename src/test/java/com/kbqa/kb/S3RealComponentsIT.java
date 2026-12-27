package com.kbqa.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import com.kbqa.kb.retrieval.LocalLexicalReranker;
import com.kbqa.kb.retrieval.Reranker;
import com.kbqa.user.JwtUtil;
import io.qdrant.client.ConditionFactory;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import io.qdrant.client.grpc.Points;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.*;
import org.springframework.ai.vectorstore.VectorStore;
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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S3-C 真实组件证据：隔离 MySQL 8.4 + 真实 Qdrant 上验证 dense/bm25 双路、RRF、重排有界与降级、空间/版本隔离。
 *
 * <p>未提供 {@code -Ds3.qdrant.port} 时整类跳过（不会被记成通过）；数据库缺省用 H2，
 * 真实证据必须显式传 {@code -Ds3.db.url=jdbc:mysql://127.0.0.1:<port>/<db>}。
 * 故障注入只 spy 本地重排器，vectore/DB 全部走真实组件。
 */
@EnabledIfSystemProperty(named = "s3.qdrant.port", matches = ".+")
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s3-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=qdrant", "agent.storage.memory=memory",
        "agent.security.api-key=s3-real-key", "agent.security.rate-limit-per-minute=100000",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.vectorstore.qdrant.collection-name=s3_kb_chunks",
        "spring.ai.vectorstore.qdrant.initialize-schema=true",
        "agent.gateway.cache.enabled=false",
        "agent.kb.index-probe=qdrant",
        "agent.kb.chunking=legacy", "agent.kb.retrieval.mode=dense", "agent.kb.retrieval.rerank=off",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class S3RealComponentsIT {

    static final String KB_COLLECTION = "s3_kb_chunks";
    static QdrantClient client;

    static {
        String port = System.getProperty("s3.qdrant.port");
        if (port != null) {
            client = new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1", Integer.parseInt(port), false).build());
            try {
                client.deleteCollectionAsync(KB_COLLECTION).get();
            } catch (Exception ignored) {
            }
        }
    }

    @TestConfiguration
    static class SyntheticEmbeddingConfig {
        @Bean
        @org.springframework.context.annotation.Primary
        EmbeddingModel s3SyntheticEmbedding() {
            return new SyntheticEmbedding();
        }
    }

    @DynamicPropertySource
    static void wiring(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> {
            String url = System.getProperty("s3.db.url", "jdbc:h2:mem:s3-real;DB_CLOSE_DELAY=-1");
            if (url.startsWith("jdbc:mysql") && !url.contains("?")) {
                url = url + "?useSSL=false&allowPublicKeyRetrieval=true";
            }
            return url;
        });
        props.add("spring.datasource.driver-class-name", () -> System.getProperty("s3.db.driver", "org.h2.Driver"));
        props.add("spring.datasource.username", () -> System.getProperty("s3.db.user", "sa"));
        props.add("spring.datasource.password", () -> System.getProperty("s3.db.password", ""));
        props.add("spring.ai.vectorstore.qdrant.host", () -> "127.0.0.1");
        props.add("spring.ai.vectorstore.qdrant.port", () -> System.getProperty("s3.qdrant.port", "6334"));
    }

    @MockitoSpyBean
    LocalLexicalReranker reranker;
    @MockitoBean
    ModelGateway gateway;
    @Autowired KnowledgeBaseService kb;
    @Autowired PermissionService permissions;
    @Autowired DocumentRepository docs;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired ChunkEligibility eligibility;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    final List<Map<String, Object>> facts = new ArrayList<>();

    @AfterAll
    void writeEvidence() throws Exception {
        if (client != null) client.close();
        String dir = System.getProperty("s3.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s3-real-components");
        payload.put("revision", System.getProperty("s3.revision", "unknown"));
        payload.put("database", jdbc.queryForList(
                "SELECT DATABASE() AS db, VERSION() AS serverVersion, CURRENT_USER() AS account"));
        payload.put("chunkColumnTypes", jdbc.queryForList(
                "SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE FROM INFORMATION_SCHEMA.COLUMNS"
                        + " WHERE TABLE_NAME='kb_chunk' AND COLUMN_NAME IN ('char_start','char_end','content_hash','page_number','heading')"
                        + " ORDER BY COLUMN_NAME"));
        payload.put("qdrantPort", System.getProperty("s3.qdrant.port"));
        payload.put("qdrantCollection", KB_COLLECTION);
        payload.put("facts", facts);
        Files.writeString(path.resolve("real-components.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(payload), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 工具

    Map<String, Object> record(String id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("db", System.getProperty("s3.db.url", "h2"));
        facts.add(row);
        return row;
    }

    String newSpace() {
        String spaceId = kb.createSpace("s3-real-" + UUID.randomUUID(), "synthetic", "private", null).getId();
        permissions.addMember(spaceId, "owner", "admin");
        return spaceId;
    }

    MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    String policy(String version, int repeat) {
        String base = "合成政策 " + version + " 退改手续费规则：起飞前 72 小时以上退票收取票面价 10% 手续费，"
                + "起飞前 24 小时内收取 30%，行李超重每公斤 100 元，政策编号 P-2024。";
        return base + " 补充条款：起飞前 48 小时退票收取 20% 手续费，改期收取 50 元。".repeat(repeat);
    }

    String token(String user) {
        return jwt.generateToken(user, user, "user");
    }

    long countPoints(String versionId) throws Exception {
        return client.countAsync(KB_COLLECTION, Points.Filter.newBuilder()
                .addMust(ConditionFactory.matchKeyword("version_id", versionId)).build(), true).get();
    }

    static List<String> ids(List<RetrievedChunk> hits) {
        return hits.stream().map(hit -> hit.chunk().getId()).toList();
    }

    // ------------------------------------------------------------------ S3-AC-02 双路

    @Test
    @Order(1)
    void denseAndBm25ChannelsReturnRealCandidatesWithSeparateScores() throws Exception {
        Map<String, Object> row = record("S3-AC-02-dense-bm25");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("channels.txt", policy("当前", 30)));
        DocumentVersion active = kb.getActiveVersion(doc.getId());
        row.put("activeVersion", active.getVersionNo());
        row.put("chunkCount", active.getChunkCount());
        row.put("qdrantPoints", countPoints(active.getId()));
        assertThat(active.getChunkCount()).isGreaterThan(1);
        assertThat(countPoints(active.getId())).isEqualTo(active.getChunkCount());

        List<RetrievedChunk> dense = kb.retrieve(space, "退改手续费 72 小时", 5, "dense", "off");
        assertThat(dense).hasSizeGreaterThan(1);
        assertThat(dense).allMatch(hit -> RetrievedChunk.SOURCE_VECTOR.equals(hit.source()));
        assertThat(dense).allMatch(hit -> hit.vectorScore() != null && hit.lexicalScore() == null);
        assertThat(dense).allMatch(hit -> active.getId().equals(hit.chunk().getVersionId()));
        row.put("denseScores", dense.stream()
                .map(hit -> Map.of("chunkId", hit.chunk().getId(), "vectorScore", hit.vectorScore())).toList());

        List<RetrievedChunk> bm25 = kb.retrieve(space, "退改手续费 72 小时", 5, "bm25", "off");
        assertThat(bm25).hasSizeGreaterThan(1);
        assertThat(bm25).allMatch(hit -> RetrievedChunk.SOURCE_BM25.equals(hit.source()));
        assertThat(bm25).allMatch(hit -> hit.bm25Score() != null && hit.vectorScore() == null);
        assertThat(bm25).allMatch(hit -> active.getId().equals(hit.chunk().getVersionId()));
        // 词项分必须单调不增（至少限这个语料，相同分数并列也不违反）
        for (int i = 1; i < bm25.size(); i++) {
            assertThat(bm25.get(i - 1).bm25Score()).isGreaterThanOrEqualTo(bm25.get(i).bm25Score());
        }
        row.put("bm25Scores", bm25.stream()
                .map(hit -> Map.of("chunkId", hit.chunk().getId(), "bm25Score", hit.bm25Score())).toList());
    }

    @Test
    @Order(2)
    void hybridRrfOnlyServesActiveVersionAndOwnSpace() throws Exception {
        Map<String, Object> row = record("S3-AC-02-hybrid-rrf");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("hybrid.txt", policy("旧版", 30)));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        kb.uploadDocument(space, file("hybrid.txt", policy("新版", 30)));
        DocumentVersion v2 = kb.getActiveVersion(doc.getId());
        assertThat(v2.getId()).isNotEqualTo(v1.getId());
        assertThat(v2.getChunkCount()).isGreaterThan(1);

        // 另一个空间放同主题文档，验证融合不会跨空间取候选
        String other = newSpace();
        kb.uploadDocument(other, file("other.txt", policy("其他空间", 30)));

        List<RetrievedChunk> hybrid = kb.retrieve(space, "退改手续费 72 小时", 5, "hybrid", "off");
        assertThat(hybrid).hasSizeGreaterThan(1);
        assertThat(hybrid).allMatch(hit -> RetrievedChunk.SOURCE_HYBRID.equals(hit.source()));
        assertThat(hybrid).allMatch(hit -> v2.getId().equals(hit.chunk().getVersionId()));
        assertThat(hybrid).allMatch(hit -> space.equals(hit.chunk().getSpaceId()));
        for (int i = 0; i < hybrid.size(); i++) {
            assertThat(hybrid.get(i).rrfRank()).isEqualTo(i + 1);
            assertThat(hybrid.get(i).vectorScore() != null || hybrid.get(i).bm25Score() != null).isTrue();
        }
        // RRF 名次由两路名次重算：Score = Σ 1/(60+rank)，并按名次顺序单调不增
        List<RetrievedChunk> dense = kb.retrieve(space, "退改手续费 72 小时", 20, "dense", "off");
        List<RetrievedChunk> bm25 = kb.retrieve(space, "退改手续费 72 小时", 20, "bm25", "off");
        Map<String, Integer> denseRank = new HashMap<>();
        for (int i = 0; i < dense.size(); i++) denseRank.put(dense.get(i).chunk().getId(), i + 1);
        Map<String, Integer> bm25Rank = new HashMap<>();
        for (int i = 0; i < bm25.size(); i++) bm25Rank.put(bm25.get(i).chunk().getId(), i + 1);
        double previousScore = Double.MAX_VALUE;
        for (RetrievedChunk hit : hybrid) {
            int dr = denseRank.getOrDefault(hit.chunk().getId(), 0);
            int br = bm25Rank.getOrDefault(hit.chunk().getId(), 0);
            double score = (dr > 0 ? 1d / (60 + dr) : 0) + (br > 0 ? 1d / (60 + br) : 0);
            assertThat(score).isGreaterThan(0);
            assertThat(score).isLessThanOrEqualTo(previousScore);
            previousScore = score;
        }
        row.put("hybridOrder", hybrid.stream()
                .map(hit -> Map.of("chunkId", hit.chunk().getId(), "rrfRank", hit.rrfRank(),
                        "vectorScore", hit.vectorScore() == null ? "null" : hit.vectorScore(),
                        "bm25Score", hit.bm25Score() == null ? "null" : hit.bm25Score())).toList());
        row.put("activeVersionServed", v2.getVersionNo());
        row.put("oldVersionCandidates", hybrid.stream()
                .filter(hit -> v1.getId().equals(hit.chunk().getVersionId())).count());
        row.put("foreignSpaceCandidates", hybrid.stream()
                .filter(hit -> !space.equals(hit.chunk().getSpaceId())).count());
    }

    // ------------------------------------------------------------------ S3-AC-03 重排

    @Test
    @Order(3)
    void rerankIsBoundedAndDegradesWithoutExpandingScope() throws Exception {
        Map<String, Object> row = record("S3-AC-03-rerank");
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("rerank.txt", policy("重排", 60)));
        DocumentVersion active = kb.getActiveVersion(doc.getId());
        String query = "退改手续费 72 小时";

        List<RetrievedChunk> hybrid = kb.retrieve(space, query, 5, "hybrid", "off");
        // 重排开启时候选池是 20（D-04），因此 scope 对照必须用同一候选池的 hybrid 结果
        List<RetrievedChunk> hybridPool = kb.retrieve(space, query, 20, "hybrid", "off");
        List<RetrievedChunk> reranked = kb.retrieve(space, query, 5, "hybrid", "local");
        assertThat(hybrid).isNotEmpty();
        assertThat(reranked).isNotEmpty().hasSizeLessThanOrEqualTo(8);
        Set<String> candidates = new HashSet<>(ids(hybridPool));
        assertThat(candidates.size()).isGreaterThan(ids(hybrid).size());
        assertThat(reranked).allMatch(hit -> candidates.contains(hit.chunk().getId()));
        assertThat(reranked).allMatch(hit -> active.getId().equals(hit.chunk().getVersionId()));
        assertThat(reranked).allMatch(hit -> hit.rerankScore() != null);
        row.put("candidates", hybridPool.size());
        row.put("reranked", reranked.size());
        row.put("rerankScopeWithinCandidates",
                reranked.stream().allMatch(hit -> candidates.contains(hit.chunk().getId())));

        Reranker.Result direct = reranker.rerank(query, hybridPool);
        row.put("rerankModel", direct.model());
        row.put("rerankElapsedMs", direct.elapsedMs());
        row.put("rerankCandidateScores", direct.scores().size());
        assertThat(direct.model()).isEqualTo(LocalLexicalReranker.MODEL_ID);
        assertThat(direct.fallbackReason()).isNull();

        // 故障：重排器异常时回退融合顺序，候选集合与顺序都不扩 scope
        doThrow(new IllegalStateException("synthetic rerank down")).when(reranker).rerank(any(), anyList());
        List<RetrievedChunk> degraded = kb.retrieve(space, query, 5, "hybrid", "local");
        reset(reranker);
        assertThat(ids(degraded)).isEqualTo(ids(hybrid));
        assertThat(degraded).allMatch(hit -> hit.rerankScore() == null);
        assertThat(degraded).allMatch(hit -> active.getId().equals(hit.chunk().getVersionId()));
        row.put("degradedIds", ids(degraded));
        row.put("hybridIds", ids(hybrid));
        assertThat(kb.retrieve(space, query, 5, "hybrid", "local")).allMatch(hit -> hit.rerankScore() != null);

        // 模型/耗时/每候选分也通过 HTTP 暴露，普通用户可见
        permissions.addMember(space, "reader", "reader");
        String body = http.perform(get("/api/kb/spaces/" + space + "/search")
                        .param("query", query).param("mode", "hybrid").param("rerank", "local")
                        .header("X-API-Key", "s3-real-key").header("Authorization", "Bearer " + token("reader")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> hits = json.readValue(body, List.class);
        assertThat(hits).isNotEmpty();
        assertThat(hits.get(0)).containsKeys("rrfRank", "bm25Score", "rerankScore", "strategy");
        assertThat(hits.get(0).get("strategy")).isEqualTo("hybrid+rerank");
        row.put("httpFirstHit", hits.get(0).keySet());
        row.put("httpStrategy", hits.get(0).get("strategy"));
    }

    // ------------------------------------------------------------------ 撤权

    @Test
    @Order(4)
    void revokedMemberLosesHybridAndRerankAccess() throws Exception {
        Map<String, Object> row = record("S3-AC-03-revocation");
        String space = newSpace();
        kb.uploadDocument(space, file("revoke.txt", policy("撤权", 15)));
        permissions.addMember(space, "reader", "reader");

        http.perform(get("/api/kb/spaces/" + space + "/search")
                        .param("query", "退改手续费").param("mode", "hybrid").param("rerank", "local")
                        .header("X-API-Key", "s3-real-key").header("Authorization", "Bearer " + token("reader")))
                .andExpect(status().isOk());
        permissions.removeMember(space, "reader");
        http.perform(get("/api/kb/spaces/" + space + "/search")
                        .param("query", "退改手续费").param("mode", "hybrid").param("rerank", "local")
                        .header("X-API-Key", "s3-real-key").header("Authorization", "Bearer " + token("reader")))
                .andExpect(status().isForbidden());
        row.put("readerBeforeRevoke", 200);
        row.put("readerAfterRevoke", 403);

        // 撤权后服务层同样不可返回候选（权限判定在入口，这一层核对 chunk 资格不因模式变化放宽）
        for (Chunk chunk : chunks.findBySpaceIdAndEnabledTrue(space)) {
            assertThat(eligibility.isCurrent(chunk, space)).isTrue();
        }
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
            for (int i = 0; i < instructions.size(); i++) {
                all.add(new Embedding(vector(instructions.get(i)), i));
            }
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
