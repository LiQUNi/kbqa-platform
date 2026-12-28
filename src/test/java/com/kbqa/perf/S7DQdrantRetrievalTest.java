package com.kbqa.perf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.user.JwtUtil;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * S7-D：S7-AC-04 的 Qdrant 条件补测（补充条件，不改写 D-08 冻结主结论）。
 *
 * <p>差异只在向量后端：S7-B 主结论用内存词法向量库，本测试连一个<b>隔离的全新 Qdrant 容器</b>，
 * 其余（16 篇合成语料、固定 10 题、并发 1/5/10、预热 2s、稳态 20s、3 轮、nearest-rank 分位、
 * 检索档阈值 300/600、600/1200、1200/2400 ms）与 D-08 完全一致。
 *
 * <p>embedding 走<b>进程内本地 OpenAI 兼容 stub</b>（确定性哈希向量，零费用），因此本条件下的数字是
 * "本地 stub embedding + 真实 Qdrant 检索"，不是真实 embedding 服务的语义质量证据，报告必须标注。
 * 默认跳过，需 {@code -Ds7d.qdrant=true} 且外部 Qdrant 可用。
 */
@EnabledIfSystemProperty(named = "s7d.qdrant", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=s7d-qdrant-placeholder",
        "spring.ai.openai.chat.model=deepseek-v4-flash",
        "spring.ai.openai.chat.options.max-tokens=256",
        "spring.ai.openai.embedding.api-key=s7d-embedding-placeholder",
        "spring.ai.openai.embedding.options.model=s7d-stub-embedding",
        "agent.storage.vector-store=qdrant",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7d-qdrant-api-key",
        "agent.security.rate-limit-per-minute=1000000",
        "spring.datasource.hikari.maximum-pool-size=24",
        "agent.kb.chunking=legacy",
        "agent.kb.retrieval.mode=hybrid",
        "agent.gateway.enabled=true",
        "agent.gateway.metering-enabled=true",
        "agent.gateway.metrics-enabled=true",
        "agent.gateway.cache.enabled=false",
        "agent.gateway.cache.collection=s7d_semantic_cache",
        "agent.gateway.prompt-store-enabled=false",
        "agent.gateway.quota.user-daily-tokens=50000000",
        "agent.gateway.quota.space-daily-tokens=500000000",
        "agent.gateway.routes.kb_qa.primary=deepseek-v4-flash",
        "agent.gateway.routes.kb_qa.fallbacks=",
        "agent.gateway.pricing.models[deepseek-v4-flash].prompt-per-million=2000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].completion-per-million=8000000",
        "management.endpoints.web.exposure.include=health,info,metrics,prometheus",
        "management.prometheus.metrics.export.enabled=true",
        "logging.level.com.kbqa.observability.http=WARN",
        "logging.level.com.kbqa.observability.qa=WARN",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=" +
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S7DQdrantRetrievalTest {

    private static final String API_KEY = "s7d-qdrant-api-key";
    private static final int EMBEDDING_DIM = 128;
    private static final HttpServer STUB = startEmbeddingStub();

    @DynamicPropertySource
    static void externalProperties(DynamicPropertyRegistry registry) {
        // embedding 指向本地 stub；Qdrant 指向批次隔离容器（宿主随机高位端口）
        registry.add("spring.ai.openai.embedding.base-url",
                () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
        String host = System.getProperty("s7d.qdrant.host", "127.0.0.1");
        String port = System.getProperty("s7d.qdrant.port", "18635");
        String collection = System.getProperty("s7d.qdrant.collection", "s7d_kb_chunks");
        registry.add("spring.ai.vectorstore.qdrant.host", () -> host);
        registry.add("spring.ai.vectorstore.qdrant.port", () -> port);
        registry.add("spring.ai.vectorstore.qdrant.collection-name", () -> collection);
        registry.add("spring.ai.vectorstore.qdrant.initialize-schema", () -> "true");
        registry.add("spring.ai.vectorstore.qdrant.use-tls", () -> "false");
    }

    /**
     * 本地 OpenAI 兼容 embedding stub：按输入文本生成确定性哈希向量。
     * 只回答"向量后端被真实使用且可检索"，不冒充真实语义 embedding。
     */
    private static HttpServer startEmbeddingStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                List<String> inputs = new ArrayList<>();
                try {
                    JsonNode node = new ObjectMapper().readTree(body);
                    JsonNode input = node.path("input");
                    if (input.isArray()) {
                        input.forEach(n -> inputs.add(n.asText()));
                    } else if (input.isTextual()) {
                        inputs.add(input.asText());
                    }
                } catch (Exception ignored) {
                    inputs.add(body);
                }
                StringBuilder data = new StringBuilder();
                for (int i = 0; i < inputs.size(); i++) {
                    if (i > 0) {
                        data.append(',');
                    }
                    data.append("{\"object\":\"embedding\",\"index\":").append(i)
                            .append(",\"embedding\":[").append(hashVector(inputs.get(i))).append("]}");
                }
                String response = "{\"object\":\"list\",\"data\":[" + data + "],"
                        + "\"model\":\"s7d-stub-embedding\",\"usage\":{\"prompt_tokens\":"
                        + (5 * Math.max(1, inputs.size())) + ",\"total_tokens\":"
                        + (5 * Math.max(1, inputs.size())) + "}}";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("无法启动 S7-D 本地 embedding stub", e);
        }
    }

    /** 字符二元组哈希向量：同文本同向量、异文本近似正交，维度固定。 */
    private static String hashVector(String text) {
        double[] v = new double[EMBEDDING_DIM];
        String normalized = text.toLowerCase(Locale.ROOT);
        for (int i = 0; i + 1 < normalized.length(); i++) {
            String bigram = normalized.substring(i, i + 2);
            v[Math.floorMod(bigram.hashCode(), EMBEDDING_DIM)] += 1.0;
        }
        double norm = 0;
        for (double d : v) {
            norm += d * d;
        }
        norm = Math.sqrt(norm);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < EMBEDDING_DIM; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.ROOT, "%.6f", norm == 0 ? 0.0 : v[i] / norm));
        }
        return sb.toString();
    }

    @LocalServerPort
    int port;
    @Autowired
    KnowledgeBaseService kb;
    @Autowired
    PermissionService permissions;
    @Autowired
    JwtUtil jwtUtil;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    ChunkRepository chunkRepository;

    @Test
    void runQdrantRetrievalCondition() throws Exception {
        Path outDir = Path.of(System.getProperty("s7d.out",
                "docs/kbqa-optimization-v1/evidence/s7-d/qdrant-condition"));
        Files.createDirectories(outDir.resolve("raw"));
        Path tmpDir = Path.of("target", "s7d-tmp");
        Files.createDirectories(tmpDir);
        List<Integer> tiers = parseTiers(System.getProperty("s7d.tiers", "1,5,10"));
        int rounds = Integer.parseInt(System.getProperty("s7d.rounds", "3"));
        String warmup = System.getProperty("s7d.warmup", "2s");
        String steady = System.getProperty("s7d.steady", "20s");
        long warmupMs = parseDurationMs(warmup);
        long steadyMs = parseDurationMs(steady);
        Path k6 = Path.of("target", "tools", "k6", "k6.exe");
        if (!Files.exists(k6)) {
            fail("缺少 k6 v0.54.0 二进制：" + k6.toAbsolutePath());
        }
        Path questionsFile = Path.of("scripts", "performance", "questions-s7.json");
        JsonNode questions = objectMapper.readTree(Files.readString(questionsFile, StandardCharsets.UTF_8));
        List<String> questionIds = new ArrayList<>();
        questions.forEach(q -> questionIds.add(q.path("id").asText()));

        String runId = "s7d-qdrant-" + UUID.randomUUID().toString().substring(0, 8);
        String spaceId = kb.createSpace("S7-D Qdrant 条件 " + runId, "S7 synthetic perf", "private", null).getId();
        String readerId = "s7d-perf-reader";
        permissions.addMember(spaceId, readerId, "reader");
        JsonNode manifestDocs = objectMapper.readTree(Files.readString(
                Path.of("docs", "kbqa-optimization-v1", "data", "corpus-manifest.json"), StandardCharsets.UTF_8));
        List<String> docPaths = new ArrayList<>();
        for (JsonNode doc : manifestDocs.path("documents")) {
            docPaths.add(doc.path("path").asText());
        }
        for (String relPath : docPaths) {
            byte[] bytes = Files.readAllBytes(Path.of(relPath));
            MockMultipartFile file = new MockMultipartFile("file",
                    Path.of(relPath).getFileName().toString(), "text/markdown", bytes);
            kb.uploadDocument(spaceId, file);
        }
        long chunkCount = chunkRepository.count();
        long docCount = kb.listDocuments(spaceId).size();

        String token = jwtUtil.generateToken(readerId, readerId, "user");
        String adminToken = jwtUtil.generateToken("s7d-perf-admin", "s7d-perf-admin", "admin");
        String baseUrl = "http://127.0.0.1:" + port;
        String collection = System.getProperty("s7d.qdrant.collection", "s7d_kb_chunks");
        String qdrantRest = System.getProperty("s7d.qdrant.rest-url", "http://127.0.0.1:18634");

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("runId", runId);
        manifest.put("condition", "qdrant-vector-store + local deterministic embedding stub (sim)");
        manifest.put("scenario", "search");
        manifest.put("note", "补充条件；D-08 冻结主结论（内存向量库）不变，本条件数字不得与主结论混用");
        manifest.put("gitSha", runGit("rev-parse HEAD").trim());
        manifest.put("gitDiffHash", sha256Hex(runGit("diff HEAD").getBytes(StandardCharsets.UTF_8)));
        manifest.put("corpusManifestSha256", sha256Hex(Files.readAllBytes(
                Path.of("docs", "kbqa-optimization-v1", "data", "corpus-manifest.json"))));
        manifest.put("corpusDocs", docPaths.size());
        manifest.put("documentsInSpace", docCount);
        manifest.put("chunkRowsInSpace", chunkCount);
        // 索引只承载 active 版本 chunk；DB 仍保留被取代版本的历史行，两者不相等属预期，必须分开计数
        int enabledChunkRows = chunkRepository.findBySpaceIdAndEnabledTrue(spaceId).size();
        manifest.put("enabledChunkRowsInSpace", enabledChunkRows);
        manifest.put("spaceMasked", "m-" + sha256Hex(spaceId.getBytes(StandardCharsets.UTF_8)).substring(0, 12));
        manifest.put("questionIds", questionIds);
        manifest.put("questionFileSha256", sha256Hex(Files.readAllBytes(questionsFile)));
        manifest.put("vectorStore", "qdrant");
        manifest.put("qdrantHost", System.getProperty("s7d.qdrant.host", "127.0.0.1"));
        manifest.put("qdrantGrpcPort", System.getProperty("s7d.qdrant.port", "18635"));
        manifest.put("qdrantRestUrl", qdrantRest);
        manifest.put("qdrantCollection", collection);
        manifest.put("embeddingMode", "local-deterministic-hash-stub");
        manifest.put("embeddingDimension", EMBEDDING_DIM);
        manifest.put("retrievalMode", kb.retrievalMode());
        manifest.put("rerankMode", kb.rerankMode());
        manifest.put("chunking", "legacy");
        manifest.put("topK", 5);
        manifest.put("modelMode", "stub(embedding only; 检索路径不调用 chat)");
        manifest.put("cacheEnabled", false);
        manifest.put("warmup", warmup);
        manifest.put("steady", steady);
        manifest.put("rounds", rounds);
        manifest.put("tiers", tiers);
        manifest.put("k6Version", "v0.54.0");
        manifest.put("k6BinarySha256", sha256Hex(Files.readAllBytes(k6)));
        manifest.put("testImplSha256", sha256Hex(Files.readAllBytes(
                Path.of("src", "test", "java", "com", "kbqa", "perf", "S7DQdrantRetrievalTest.java"))));
        manifest.put("appPort", port);
        manifest.put("dbName", "jdbc:h2:mem:s7d");
        manifest.put("jvmArgs", ManagementFactory.getRuntimeMXBean().getInputArguments());
        manifest.put("javaVersion", System.getProperty("java.version"));
        manifest.put("cpuCount", Runtime.getRuntime().availableProcessors());
        manifest.put("osName", System.getProperty("os.name") + " " + System.getProperty("os.version"));
        manifest.put("thresholds", thresholds());

        Map<String, Object> results = new LinkedHashMap<>();
        results.put("manifest", manifest);
        List<Map<String, Object>> tierSummaries = new ArrayList<>();
        boolean allGatesPass = true;

        for (int tier : tiers) {
            List<Double> mergedSamples = new ArrayList<>();
            int totalSuccess = 0;
            int totalRequests = 0;
            List<Map<String, Object>> tierRounds = new ArrayList<>();
            for (int round = 1; round <= rounds; round++) {
                Path raw = tmpDir.resolve("search-c" + tier + "-r" + round + ".json");
                Path log = outDir.resolve("raw").resolve("search-c" + tier + "-r" + round + ".log");
                List<String> cmd = List.of(
                        k6.toAbsolutePath().toString(), "run", "--quiet", "--no-usage-report",
                        "--out", "json=" + raw.toAbsolutePath(),
                        "-e", "SCENARIO=search",
                        "-e", "BASE_URL=" + baseUrl,
                        "-e", "API_KEY=" + API_KEY,
                        "-e", "TOKEN=" + token,
                        "-e", "SPACE_ID=" + spaceId,
                        "-e", "CONCURRENCY=" + tier,
                        "-e", "WARMUP=" + warmup,
                        "-e", "STEADY=" + steady,
                        Path.of("scripts", "performance", "k6-load.js").toAbsolutePath().toString());
                ProcessBuilder pb = new ProcessBuilder(cmd);
                pb.directory(Path.of(".").toAbsolutePath().normalize().toFile());
                pb.redirectErrorStream(true);
                Process process = pb.start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader reader = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        out.append(line).append('\n');
                    }
                }
                boolean finished = process.waitFor(steadyMs + warmupMs + 60_000, TimeUnit.MILLISECONDS);
                if (!finished) {
                    process.destroyForcibly();
                    fail("k6 超时：qdrant c=" + tier + " r=" + round);
                }
                Files.writeString(log, out.toString(), StandardCharsets.UTF_8);
                assertEquals(0, process.exitValue(), "k6 非 0 退出：qdrant c=" + tier + " r=" + round);

                List<Sample> samples = parseSamples(raw);
                if (samples.isEmpty()) {
                    fail("k6 原始样本为空：" + raw);
                }
                StringBuilder compact = new StringBuilder();
                for (Sample s : samples) {
                    compact.append("{\"timeMs\":").append(s.epochMs())
                            .append(",\"durationMs\":").append(s.durationMs())
                            .append(",\"status\":\"").append(s.status()).append("\"}\n");
                }
                Files.writeString(outDir.resolve("raw").resolve("search-c" + tier + "-r" + round + ".jsonl"),
                        compact.toString(), StandardCharsets.UTF_8);
                Files.deleteIfExists(raw);
                long steadyStart = samples.get(0).epochMs() + warmupMs;
                List<Sample> steadySamples = samples.stream().filter(s -> s.epochMs() >= steadyStart).toList();
                if (steadySamples.isEmpty()) {
                    fail("稳态窗口样本为空：qdrant c=" + tier + " r=" + round);
                }
                List<Double> durations = steadySamples.stream().map(Sample::durationMs).sorted().toList();
                int success = (int) steadySamples.stream().filter(s -> "200".equals(s.status())).count();
                double errorRate = 1.0 - (double) success / steadySamples.size();
                double p50 = nearestRank(durations, 0.50);
                double p95 = nearestRank(durations, 0.95);
                double p99 = nearestRank(durations, 0.99);
                Map<String, Object> roundResult = new LinkedHashMap<>();
                roundResult.put("tier", tier);
                roundResult.put("round", round);
                roundResult.put("samples", steadySamples.size());
                roundResult.put("success", success);
                roundResult.put("errorRate", errorRate);
                roundResult.put("p50Ms", p50);
                roundResult.put("p95Ms", p95);
                roundResult.put("p99Ms", p99);
                roundResult.put("throughputRps", steadySamples.size() / (steadyMs / 1000.0));
                if (round == 1) {
                    roundResult.put("coldFirstTenMs",
                            samples.stream().limit(10).map(Sample::durationMs).toList());
                }
                roundResult.put("gatePass", roundPass(tier, errorRate, p95, p99));
                allGatesPass &= Boolean.TRUE.equals(roundResult.get("gatePass"));
                tierRounds.add(roundResult);
                mergedSamples.addAll(durations);
                totalSuccess += success;
                totalRequests += steadySamples.size();
                System.out.println("[S7-D] qdrant tier=" + tier + " round=" + round
                        + " n=" + steadySamples.size() + " err=" + String.format(Locale.ROOT, "%.4f", errorRate)
                        + " p50=" + String.format(Locale.ROOT, "%.1f", p50)
                        + " p95=" + String.format(Locale.ROOT, "%.1f", p95)
                        + " p99=" + String.format(Locale.ROOT, "%.1f", p99)
                        + " gate=" + roundResult.get("gatePass"));
            }
            List<Double> merged = mergedSamples.stream().sorted().toList();
            Map<String, Object> tierSummary = new LinkedHashMap<>();
            tierSummary.put("tier", tier);
            tierSummary.put("samples", totalRequests);
            tierSummary.put("success", totalSuccess);
            tierSummary.put("errorRate", 1.0 - (double) totalSuccess / totalRequests);
            tierSummary.put("p50Ms", nearestRank(merged, 0.50));
            tierSummary.put("p95Ms", nearestRank(merged, 0.95));
            tierSummary.put("p99Ms", nearestRank(merged, 0.99));
            tierSummary.put("allRoundsPass", tierRounds.stream()
                    .allMatch(r -> Boolean.TRUE.equals(r.get("gatePass"))));
            tierSummary.put("rounds", tierRounds);
            tierSummaries.add(tierSummary);
        }
        results.put("allGatesPass", allGatesPass);
        results.put("tiers", tierSummaries);
        results.put("endedAt", Instant.now().toString());

        // Qdrant 侧核对：集合真实存在、点数与 DB chunk 数一致（证明检索确实走 Qdrant 而非回退内存）
        Map<String, Object> qdrantInfo = new LinkedHashMap<>();
        HttpClient http = HttpClient.newHttpClient();
        HttpResponse<String> collectionResp = http.send(HttpRequest.newBuilder()
                        .uri(URI.create(qdrantRest + "/collections/" + collection))
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        qdrantInfo.put("collectionStatus", collectionResp.statusCode());
        qdrantInfo.put("collectionBody", collectionResp.body());
        JsonNode collectionBody = objectMapper.readTree(collectionResp.body());
        long pointsCount = collectionBody.path("result").path("points_count").asLong(-1);
        long indexedVectors = collectionBody.path("result").path("indexed_vectors_count").asLong(-1);
        qdrantInfo.put("pointsCount", pointsCount);
        qdrantInfo.put("indexedVectorsCount", indexedVectors);
        qdrantInfo.put("enabledChunkRowsInSpace", enabledChunkRows);
        qdrantInfo.put("note", "indexed_vectors_count=0 表示语料规模低于 Qdrant indexing_threshold(10000)，"
                + "检索走全量扫描而非 HNSW 图；本条件只代表小语料 + 全量扫描表现");
        results.put("qdrantCollection", qdrantInfo);

        HttpResponse<String> scrape = http.send(HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/actuator/prometheus"))
                        .header("X-API-Key", API_KEY)
                        .header("Authorization", "Bearer " + adminToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Files.writeString(outDir.resolve("prometheus-after-search.txt"), scrape.body(), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("manifest-search.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("results-search.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(results), StandardCharsets.UTF_8);

        assertTrue(chunkCount > 0, "语料入库后应有 chunk");
        assertEquals(200, collectionResp.statusCode(), "Qdrant 集合查询失败：" + collectionResp.body());
        assertTrue(collectionResp.body().contains("\"status\":\"green\"")
                        || collectionResp.body().contains("\"status\":\"yellow\""),
                "Qdrant 集合未就绪：" + collectionResp.body());
        // 检索确实走 Qdrant：索引点数必须等于 active chunk 行数（不是 DB 全部历史行）
        assertEquals(enabledChunkRows, pointsCount,
                "Qdrant 点数与 active chunk 行数不一致（检索可能未全部落库）：points=" + pointsCount
                        + " enabledChunkRows=" + enabledChunkRows
                        + " totalChunkRows=" + chunkCount);
        assertTrue(allGatesPass, "Qdrant 条件下存在未达 D-08 检索阈值的轮次，详见 results-search.json");
    }

    private static Map<String, Object> thresholds() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("errorRateMax", 0.01);
        t.put("search", Map.of(1, List.of(300, 600), 5, List.of(600, 1200), 10, List.of(1200, 2400)));
        t.put("note", "沿用 D-08 检索档 P95/P99（ms）；补充条件不改阈值");
        return t;
    }

    private static boolean roundPass(int tier, double errorRate, double p95, double p99) {
        Map<Integer, List<Integer>> limits = Map.of(1, List.of(300, 600), 5, List.of(600, 1200),
                10, List.of(1200, 2400));
        List<Integer> limit = limits.get(tier);
        if (limit == null) {
            return false;
        }
        return errorRate <= 0.01 && p95 <= limit.get(0) && p99 <= limit.get(1);
    }

    private record Sample(long epochMs, double durationMs, String status) {
    }

    private List<Sample> parseSamples(Path raw) throws Exception {
        List<Sample> samples = new ArrayList<>();
        try (BufferedReader reader = Files.newBufferedReader(raw, StandardCharsets.UTF_8)) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (!line.contains("\"metric\":\"http_req_duration\"")) {
                    continue;
                }
                JsonNode node = objectMapper.readTree(line);
                if (!"Point".equals(node.path("type").asText())) {
                    continue;
                }
                JsonNode data = node.path("data");
                long ts = Instant.parse(data.path("time").asText()).toEpochMilli();
                samples.add(new Sample(ts, data.path("value").asDouble(),
                        data.path("tags").path("status").asText("0")));
            }
        }
        samples.sort(Comparator.comparingLong(Sample::epochMs));
        return samples;
    }

    private static double nearestRank(List<Double> sortedAscending, double p) {
        int n = sortedAscending.size();
        if (n == 0) {
            return Double.NaN;
        }
        int rank = Math.max(1, Math.min(n, (int) Math.ceil(p * n)));
        return sortedAscending.get(rank - 1);
    }

    private static List<Integer> parseTiers(String raw) {
        List<Integer> tiers = new ArrayList<>();
        for (String part : raw.split(",")) {
            tiers.add(Integer.parseInt(part.trim()));
        }
        return tiers;
    }

    private static long parseDurationMs(String value) {
        String v = value.trim().toLowerCase(Locale.ROOT);
        if (v.endsWith("ms")) {
            return Long.parseLong(v.substring(0, v.length() - 2));
        }
        if (v.endsWith("s")) {
            return Long.parseLong(v.substring(0, v.length() - 1)) * 1000L;
        }
        throw new IllegalArgumentException("不支持的时间单位: " + value);
    }

    private String runGit(String args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of(args.split("\\s+")));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        p.waitFor(15, TimeUnit.SECONDS);
        return out;
    }

    private static String sha256Hex(byte[] bytes) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        return HexFormat.of().formatHex(md.digest(bytes));
    }
}
