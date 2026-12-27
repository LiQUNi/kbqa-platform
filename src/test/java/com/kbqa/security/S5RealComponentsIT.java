package com.kbqa.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.SemanticCache;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.KnowledgeSpace;
import com.kbqa.memory.ChatMemoryService;
import com.kbqa.user.JwtUtil;
import io.qdrant.client.QdrantClient;
import io.qdrant.client.QdrantGrpcClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * S5-AC-02/03 真实组件证据：隔离 MySQL + Qdrant（检索与语义缓存）+ Redis（会话记忆）。
 *
 * <p>未提供 {@code -Ds5.mysql.url} 时整类跳过，不会被记成通过。
 * 真实入口走 MockMvc + JWT + API Key；权限判定仍由服务端完成。
 */
@EnabledIfSystemProperty(named = "s5.mysql.url", matches = ".+")
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s5-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=qdrant", "agent.storage.memory=redis",
        "agent.security.api-key=s5-real-key", "agent.security.rate-limit-per-minute=100000",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.ai.vectorstore.qdrant.collection-name=s5_kb_chunks",
        "spring.ai.vectorstore.qdrant.initialize-schema=true",
        "agent.gateway.cache.enabled=true",
        "agent.gateway.cache.collection=s5_semantic_cache",
        "agent.gateway.cache.similarity-threshold=0.92",
        "agent.kb.index-probe=qdrant",
        "agent.kb.chunking=legacy", "agent.kb.retrieval.mode=hybrid", "agent.kb.retrieval.rerank=off"
})
@AutoConfigureMockMvc
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class S5RealComponentsIT {

    static final String API_KEY = "s5-real-key";
    static final String KB_COLLECTION = "s5_kb_chunks";
    static QdrantClient client;

    static {
        String port = System.getProperty("s5.qdrant.port");
        if (port != null) {
            client = new QdrantClient(QdrantGrpcClient.newBuilder("127.0.0.1", Integer.parseInt(port), false).build());
            try {
                client.deleteCollectionAsync(KB_COLLECTION).get();
                client.deleteCollectionAsync("s5_semantic_cache").get();
            } catch (Exception ignored) {
            }
        }
    }

    @DynamicPropertySource
    static void wiring(DynamicPropertyRegistry props) {
        props.add("spring.datasource.url", () -> {
            String url = System.getProperty("s5.mysql.url", "");
            if (url.startsWith("jdbc:mysql") && !url.contains("?")) {
                url = url + "?useSSL=false&allowPublicKeyRetrieval=true";
            }
            return url;
        });
        props.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
        props.add("spring.datasource.username", () -> System.getProperty("s5.mysql.user", "root"));
        props.add("spring.datasource.password", () -> System.getProperty("s5.mysql.password", ""));
        props.add("spring.ai.vectorstore.qdrant.host", () -> "127.0.0.1");
        props.add("spring.ai.vectorstore.qdrant.port", () -> System.getProperty("s5.qdrant.port", "6334"));
        props.add("spring.data.redis.host", () -> "127.0.0.1");
        props.add("spring.data.redis.port", () -> System.getProperty("s5.redis.port", "6379"));
    }

    @TestConfiguration
    static class SyntheticEmbeddingConfig {
        @Bean
        @org.springframework.context.annotation.Primary
        EmbeddingModel s5SyntheticEmbedding() {
            return new SyntheticEmbedding();
        }
    }

    @Autowired KnowledgeBaseService kb;
    @Autowired PermissionService permissions;
    @Autowired JwtUtil jwt;
    @Autowired MockMvc http;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ChatMemoryService memory;
    @Autowired SemanticCache cache;

    final List<Map<String, Object>> facts = new ArrayList<>();

    @AfterAll
    void writeEvidence() throws Exception {
        if (client != null) client.close();
        String dir = System.getProperty("s5.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s5-real-components");
        payload.put("revision", System.getProperty("s5.revision", "unknown"));
        payload.put("database", jdbc.queryForList("SELECT DATABASE() AS db, VERSION() AS serverVersion"));
        payload.put("qdrantPort", System.getProperty("s5.qdrant.port"));
        payload.put("redisPort", System.getProperty("s5.redis.port"));
        payload.put("memoryBackend", memory.getStorageType());
        payload.put("facts", facts);
        Files.writeString(path.resolve("real-components.json"),
                json.writerWithDefaultPrettyPrinter().writeValueAsString(payload), StandardCharsets.UTF_8);
    }

    @Test
    @Order(1)
    void twoAccountsCannotReachEachOthersSpaceByDirectId() throws Exception {
        Map<String, Object> row = record("S5-AC-02-direct-id");
        String spaceA = newSpace("a");
        String spaceB = newSpace("b");
        permissions.addMember(spaceA, "user-a", "admin");
        permissions.addMember(spaceB, "user-b", "admin");
        Document docB = kb.uploadDocument(spaceB, file("b.txt", "退改手续费：起飞前 72 小时以上收取 10%。"));

        String tokenA = token("user-a");
        String tokenB = token("user-b");

        http.perform(get("/api/kb/spaces/{id}/documents", spaceB).headers(auth(tokenA)))
                .andExpect(status().isForbidden());
        http.perform(get("/api/kb/documents/{id}/versions", docB.getId()).headers(auth(tokenA)))
                .andExpect(status().isForbidden());
        http.perform(post("/api/kb/spaces/{id}/ask", spaceB).headers(auth(tokenA))
                        .contentType("application/json")
                        .content("{\"question\":\"退改手续费怎么收？\"}"))
                .andExpect(status().isForbidden());
        http.perform(get("/api/kb/spaces/{id}/documents", spaceB).headers(auth(tokenB)))
                .andExpect(status().isOk());

        row.put("spaceA", spaceA);
        row.put("spaceB", spaceB);
        row.put("forbidden", List.of("documents", "versions", "ask"));
        row.put("ownerReadStatus", 200);
    }

    @Test
    @Order(2)
    void publicSpaceDeniedMemberIsBlockedAtRealEntry() throws Exception {
        Map<String, Object> row = record("S5-AC-02-public-denied");
        KnowledgeSpace space = kb.createSpace("s5-public-" + UUID.randomUUID(), "synthetic", "public", null);
        permissions.addMember(space.getId(), "user-denied", "denied");

        http.perform(get("/api/kb/spaces/{id}/documents", space.getId()).headers(auth(token("user-denied"))))
                .andExpect(status().isForbidden());
        http.perform(get("/api/kb/spaces/{id}/documents", space.getId()).headers(auth(token("user-other"))))
                .andExpect(status().isOk());

        String body = http.perform(get("/api/kb/spaces").headers(auth(token("user-denied"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).doesNotContain(space.getId());

        row.put("space", space.getId());
        row.put("deniedStatus", 403);
        row.put("outsiderStatus", 200);
        row.put("deniedSeesInList", false);
    }

    @Test
    @Order(3)
    void cacheScopeChangesAfterRevocationAndOldVectorEntryIsUnreachable() {
        Map<String, Object> row = record("S5-AC-03-cache-scope");
        String space = newSpace("cache");
        permissions.addMember(space, "user-cache", "reader");

        String scopeBefore = kb.cacheScope(space, "user-cache");
        cache.store(space, "退改手续费怎么收？", "fake-model", "SECRET-ANSWER-BEFORE-REVOKE",
                "kb-qa-plain", 1, scopeBefore);
        assertThat(cache.lookup(space, "退改手续费怎么收？", "fake-model", "kb-qa-plain", 1, scopeBefore))
                .as("同 scope 应命中（证明缓存向量真实可用）").isPresent();

        permissions.addMember(space, "user-cache", "denied");
        String scopeAfter = kb.cacheScope(space, "user-cache");

        assertThat(scopeAfter).as("撤权后 scope 必须变化").isNotEqualTo(scopeBefore);
        assertThat(cache.lookup(space, "退改手续费怎么收？", "fake-model", "kb-qa-plain", 1, scopeAfter))
                .as("新 scope 不得复用旧答案").isEmpty();

        row.put("scopeBefore", scopeBefore);
        row.put("scopeAfter", scopeAfter);
        row.put("hitBefore", true);
        row.put("hitAfter", false);
    }

    @Test
    @Order(4)
    void redisChatMemoryIsIsolatedPerUserAndRevocationBlocksRealEntry() throws Exception {
        Map<String, Object> row = record("S5-AC-03-redis-and-race");
        String convId = "shared-" + UUID.randomUUID();
        memory.addUserMessage("user-a::" + convId, "A 的私有上下文");
        memory.addUserMessage("user-b::" + convId, "B 的私有上下文");
        assertThat(memory.getHistory("user-a::" + convId))
                .extracting(message -> message.getText())
                .containsExactly("A 的私有上下文");
        assertThat(memory.getHistory("user-b::" + convId))
                .extracting(message -> message.getText())
                .containsExactly("B 的私有上下文");

        String space = newSpace("race");
        permissions.addMember(space, "user-race", "admin");
        String token = token("user-race");
        ExecutorService pool = Executors.newFixedThreadPool(8);
        AtomicInteger forbidden = new AtomicInteger();
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger serverErrors = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            futures.add(pool.submit(() -> {
                start.await();
                try {
                    int status = http.perform(get("/api/kb/spaces/{id}/documents", space).headers(auth(token)))
                            .andReturn().getResponse().getStatus();
                    if (status == 200) ok.incrementAndGet();
                    else if (status == 403) forbidden.incrementAndGet();
                    else if (status >= 500) serverErrors.incrementAndGet();
                } catch (Exception e) {
                    serverErrors.incrementAndGet();
                }
                return null;
            }));
        }
        start.countDown();
        Thread.sleep(20);
        permissions.addMember(space, "user-race", "denied");
        for (Future<?> future : futures) {
            future.get(20, TimeUnit.SECONDS);
        }
        pool.shutdownNow();

        http.perform(get("/api/kb/spaces/{id}/documents", space).headers(auth(token)))
                .andExpect(status().isForbidden());

        // 撤权完成后的并发请求必须全部 403（确定性，不依赖竞态窗口）
        int postRevokeForbidden = 0;
        for (int round = 0; round < 3; round++) {
            ExecutorService postPool = Executors.newFixedThreadPool(4);
            List<Future<Integer>> posts = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                posts.add(postPool.submit(() -> http.perform(
                                get("/api/kb/spaces/{id}/documents", space).headers(auth(token)))
                        .andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> post : posts) {
                if (post.get(20, TimeUnit.SECONDS) == 403) postRevokeForbidden++;
            }
            postPool.shutdownNow();
        }

        assertThat(serverErrors.get()).as("撤权竞态不得产生 5xx").isZero();
        assertThat(postRevokeForbidden).as("撤权后并发请求必须全部 403").isEqualTo(12);

        row.put("memoryBackend", memory.getStorageType());
        row.put("redisIsolated", true);
        row.put("concurrentOkBeforeRevoke", ok.get());
        row.put("concurrentForbidden", forbidden.get());
        row.put("concurrentServerErrors", serverErrors.get());
        row.put("postRevokeForbidden", postRevokeForbidden);
        row.put("postRevokeStatus", 403);
    }

    // ------------------------------------------------------------------ 工具

    private Map<String, Object> record(String id) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        facts.add(row);
        return row;
    }

    private String newSpace(String tag) {
        return kb.createSpace("s5-" + tag + "-" + UUID.randomUUID(), "synthetic", "team", null).getId();
    }

    private String token(String user) {
        return jwt.generateToken(user, user, "user");
    }

    private org.springframework.http.HttpHeaders auth(String token) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.add("Authorization", "Bearer " + token);
        headers.add("X-API-Key", API_KEY);
        return headers;
    }

    private MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    /** 确定性合成 embedding：只为让 Qdrant 可用，不代表真实语义质量。 */
    static class SyntheticEmbedding implements EmbeddingModel {
        @Override
        public EmbeddingResponse call(EmbeddingRequest request) {
            List<org.springframework.ai.embedding.Embedding> embeddings = request.getInstructions().stream()
                    .map(text -> new org.springframework.ai.embedding.Embedding(vector(text), 0))
                    .toList();
            return new EmbeddingResponse(embeddings);
        }

        @Override
        public float[] embed(org.springframework.ai.document.Document document) {
            return vector(document.getText());
        }

        static float[] vector(String text) {
            float[] values = new float[64];
            String normalized = text == null ? "" : text;
            for (int i = 0; i < normalized.length(); i++) {
                values[Math.floorMod(normalized.charAt(i) * 31 + i, values.length)] += 1f;
            }
            float norm = 0f;
            for (float value : values) norm += value * value;
            norm = (float) Math.sqrt(Math.max(norm, 1e-6));
            for (int i = 0; i < values.length; i++) values[i] /= norm;
            return values;
        }
    }
}
