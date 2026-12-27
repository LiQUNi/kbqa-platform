package com.kbqa.perf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.GatewayProperties;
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
 * S7-B：按 D-08 冻结协议执行 stub 负载（检索 only / 问答 stub），默认跳过，需 -Ds7.load=true。
 *
 * <p>真实 HTTP：安全过滤 → Controller → Service → 检索/网关/信任；模型指向进程内本地 OpenAI 兼容 stub。
 * 每个场景每档位按 D-08 跑多轮（默认 3 轮，预热 2s + 稳态 20s），原始样本由 k6 输出后重算 nearest-rank 分位。
 */
@EnabledIfSystemProperty(named = "s7.load", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=s7-perf-placeholder",
        "spring.ai.openai.chat.model=deepseek-v4-flash",
        "spring.ai.openai.chat.options.max-tokens=256",
        "agent.storage.vector-store=memory",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7-perf-api-key",
        "agent.security.rate-limit-per-minute=1000000",
        "spring.datasource.hikari.maximum-pool-size=24",
        "agent.kb.chunking=legacy",
        "agent.kb.retrieval.mode=hybrid",
        "agent.gateway.enabled=true",
        "agent.gateway.metering-enabled=true",
        "agent.gateway.metrics-enabled=true",
        "agent.gateway.cache.enabled=false",
        "agent.gateway.prompt-store-enabled=false",
        "agent.gateway.quota.user-daily-tokens=50000000",
        "agent.gateway.quota.space-daily-tokens=500000000",
        "agent.gateway.routes.kb_qa.primary=deepseek-v4-flash",
        "agent.gateway.routes.kb_qa.fallbacks=",
        "agent.gateway.pricing.models[deepseek-v4-flash].prompt-per-million=2000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].completion-per-million=8000000",
        "management.endpoints.web.exposure.include=health,info,metrics,prometheus",
        "management.prometheus.metrics.export.enabled=true",
        // 压测期间关闭逐请求 INFO 控制台日志，避免同步 stdout I/O 扭曲测量；trace 功能由 S7-A 单独验证
        "logging.level.com.kbqa.observability.http=WARN",
        "logging.level.com.kbqa.observability.qa=WARN",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=" +
                "org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S7BLoadTest {

    private static final String API_KEY = "s7-perf-api-key";
    private static final String STUB_ANSWER = "根据资料，具体规则以知识库当前有效版本为准 [1]。";
    private static final HttpServer STUB = startStub();

    @DynamicPropertySource
    static void stubProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] req = exchange.getRequestBody().readAllBytes();
                String path = exchange.getRequestURI().getPath();
                String body;
                if (path.contains("embedding")) {
                    body = "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,"
                            + "\"embedding\":[0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8]}],"
                            + "\"model\":\"s7-stub-embedding\",\"usage\":{\"prompt_tokens\":5,\"total_tokens\":5}}";
                } else {
                    body = "{\"id\":\"chatcmpl-s7-perf\",\"object\":\"chat.completion\",\"created\":1,"
                            + "\"model\":\"deepseek-v4-flash\",\"choices\":[{\"index\":0,\"message\":"
                            + "{\"role\":\"assistant\",\"content\":\"" + STUB_ANSWER + "\"},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":30,\"total_tokens\":130}}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("无法启动 k6 负载用本地 OpenAI stub", e);
        }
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
    GatewayProperties gatewayProperties;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    ChunkRepository chunkRepository;
    @Autowired
    org.springframework.core.env.Environment environment;

    @Test
    void runFrozenLoadProtocol() throws Exception {
        String scenario = System.getProperty("s7.b.scenario", "search");
        if (!List.of("search", "ask").contains(scenario)) {
            fail("不支持的 s7.b.scenario=" + scenario);
        }
        Path outDir = Path.of(System.getProperty("s7.b.out", "target/s7b"));
        Files.createDirectories(outDir.resolve("raw"));
        Path tmpDir = Path.of("target", "s7b-tmp");
        Files.createDirectories(tmpDir);
        List<Integer> tiers = parseTiers(System.getProperty("s7.b.tiers", "1,5,10"));
        int rounds = Integer.parseInt(System.getProperty("s7.b.rounds", "3"));
        String warmup = System.getProperty("s7.b.warmup", "2s");
        String steady = System.getProperty("s7.b.steady", "20s");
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

        // 播种：冻结语料 16 篇全部入同一隔离空间；数据归属幂等只在本进程内存 H2/向量库
        String runId = "s7-" + scenario + "-" + UUID.randomUUID().toString().substring(0, 8);
        String spaceName = "S7 性能空间 " + runId;
        String spaceId = kb.createSpace(spaceName, "S7 synthetic perf", "private", null).getId();
        String readerId = "s7-perf-reader";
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
        String adminToken = jwtUtil.generateToken("s7-perf-admin", "s7-perf-admin", "admin");
        String baseUrl = "http://127.0.0.1:" + port;

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("runId", runId);
        manifest.put("scenario", scenario);
        manifest.put("gitSha", runGit("rev-parse HEAD").trim());
        manifest.put("gitDiffHash", sha256Hex(runGit("diff HEAD").getBytes(StandardCharsets.UTF_8)));
        manifest.put("corpusManifestSha256", sha256Hex(Files.readAllBytes(
                Path.of("docs", "kbqa-optimization-v1", "data", "corpus-manifest.json"))));
        manifest.put("corpusDocs", docPaths.size());
        manifest.put("documentsInSpace", docCount);
        manifest.put("chunkRowsInSpace", chunkCount);
        manifest.put("spaceMasked", "m-" + sha256Hex(spaceId.getBytes(StandardCharsets.UTF_8)).substring(0, 12));
        manifest.put("questionIds", questionIds);
        manifest.put("questionFileSha256", sha256Hex(Files.readAllBytes(questionsFile)));
        manifest.put("retrievalMode", kb.retrievalMode());
        manifest.put("rerankMode", kb.rerankMode());
        manifest.put("chunking", "legacy");
        manifest.put("topK", 5);
        manifest.put("promptStoreEnabled", gatewayProperties.isPromptStoreEnabled());
        manifest.put("modelMode", "stub");
        manifest.put("models", List.of("deepseek-v4-flash"));
        manifest.put("cacheEnabled", gatewayProperties.getCache().isEnabled());
        manifest.put("warmup", warmup);
        manifest.put("steady", steady);
        manifest.put("rounds", rounds);
        manifest.put("tiers", tiers);
        manifest.put("k6Version", "v0.54.0");
        manifest.put("k6BinarySha256", sha256Hex(Files.readAllBytes(k6)));
        manifest.put("stubImplSha256", sha256Hex(Files.readAllBytes(
                Path.of("src", "test", "java", "com", "kbqa", "perf", "S7BLoadTest.java"))));
        manifest.put("observabilityLogLevel", "WARN");
        manifest.put("rawSampleFormat", "compact-per-request-jsonl");
        manifest.put("hikariMaximumPoolSize",
                environment.getProperty("spring.datasource.hikari.maximum-pool-size", "default"));
        manifest.put("appPort", port);
        manifest.put("dbName", "jdbc:h2:mem:s7perf");
        manifest.put("jvmArgs", ManagementFactory.getRuntimeMXBean().getInputArguments());
        manifest.put("javaVersion", System.getProperty("java.version"));
        manifest.put("thresholds", thresholds());

        Map<String, Object> results = new LinkedHashMap<>();
        results.put("manifest", manifest);
        List<Map<String, Object>> allRounds = new ArrayList<>();
        List<Map<String, Object>> tierSummaries = new ArrayList<>();
        boolean allGatesPass = true;

        for (int tier : tiers) {
            List<double[]> mergedSamples = new ArrayList<>();
            int totalSuccess = 0;
            int totalRequests = 0;
            List<Map<String, Object>> tierRounds = new ArrayList<>();
            for (int round = 1; round <= rounds; round++) {
                Path raw = tmpDir.resolve(scenario + "-c" + tier + "-r" + round + ".json");
                Path log = outDir.resolve("raw").resolve(scenario + "-c" + tier + "-r" + round + ".log");
                List<String> cmd = List.of(
                        k6.toAbsolutePath().toString(), "run", "--quiet", "--no-usage-report",
                        "--out", "json=" + raw.toAbsolutePath(),
                        "-e", "SCENARIO=" + scenario,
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
                    fail("k6 超时：" + scenario + " c=" + tier + " r=" + round);
                }
                Files.writeString(log, out.toString(), StandardCharsets.UTF_8);
                assertEquals(0, process.exitValue(), "k6 非 0 退出：" + scenario + " c=" + tier + " r=" + round);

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
                Files.writeString(outDir.resolve("raw").resolve(scenario + "-c" + tier + "-r" + round + ".jsonl"),
                        compact.toString(), StandardCharsets.UTF_8);
                Files.deleteIfExists(raw);
                long firstTs = samples.get(0).epochMs();
                long steadyStart = firstTs + warmupMs;
                List<Sample> steadySamples = samples.stream().filter(s -> s.epochMs() >= steadyStart).toList();
                if (steadySamples.isEmpty()) {
                    fail("稳态窗口样本为空：" + scenario + " c=" + tier + " r=" + round);
                }
                List<Double> durations = steadySamples.stream().map(Sample::durationMs).sorted().toList();
                int success = (int) steadySamples.stream().filter(s -> "200".equals(s.status())).count();
                double errorRate = 1.0 - (double) success / steadySamples.size();
                double p50 = nearestRank(durations, 0.50);
                double p95 = nearestRank(durations, 0.95);
                double p99 = nearestRank(durations, 0.99);
                double qps = steadySamples.size() / (steadyMs / 1000.0);
                Map<String, Object> roundResult = new LinkedHashMap<>();
                roundResult.put("tier", tier);
                roundResult.put("round", round);
                roundResult.put("samples", steadySamples.size());
                roundResult.put("success", success);
                roundResult.put("errorRate", errorRate);
                roundResult.put("p50Ms", p50);
                roundResult.put("p95Ms", p95);
                roundResult.put("p99Ms", p99);
                roundResult.put("throughputRps", qps);
                if (round == 1) {
                    List<Double> firstTen = samples.stream().limit(10).map(Sample::durationMs).toList();
                    roundResult.put("coldFirstTenMs", firstTen);
                }
                roundResult.put("gatePass", roundPass(scenario, tier, errorRate, p95, p99));
                allGatesPass &= Boolean.TRUE.equals(roundResult.get("gatePass"));
                tierRounds.add(roundResult);
                allRounds.add(roundResult);
                mergedSamples.addAll(durations.stream().map(d -> new double[]{d}).toList());
                totalSuccess += success;
                totalRequests += steadySamples.size();
                System.out.println("[S7-B] scenario=" + scenario + " tier=" + tier + " round=" + round
                        + " n=" + steadySamples.size() + " err=" + String.format(Locale.ROOT, "%.4f", errorRate)
                        + " p50=" + String.format(Locale.ROOT, "%.1f", p50)
                        + " p95=" + String.format(Locale.ROOT, "%.1f", p95)
                        + " p99=" + String.format(Locale.ROOT, "%.1f", p99)
                        + " gate=" + roundResult.get("gatePass"));
            }
            List<Double> merged = mergedSamples.stream().map(a -> a[0]).sorted().toList();
            double mergedError = 1.0 - (double) totalSuccess / totalRequests;
            Map<String, Object> tierSummary = new LinkedHashMap<>();
            tierSummary.put("tier", tier);
            tierSummary.put("samples", totalRequests);
            tierSummary.put("success", totalSuccess);
            tierSummary.put("errorRate", mergedError);
            tierSummary.put("p50Ms", nearestRank(merged, 0.50));
            tierSummary.put("p95Ms", nearestRank(merged, 0.95));
            tierSummary.put("p99Ms", nearestRank(merged, 0.99));
            tierSummary.put("allRoundsPass", tierRounds.stream().allMatch(r -> Boolean.TRUE.equals(r.get("gatePass"))));
            tierSummary.put("rounds", tierRounds);
            tierSummaries.add(tierSummary);
        }
        results.put("allGatesPass", allGatesPass);
        results.put("tiers", tierSummaries);
        results.put("endedAt", Instant.now().toString());

        // 保存 Prometheus 快照（含 JVM/自定义指标）
        HttpResponse<String> scrape = HttpClient.newHttpClient().send(HttpRequest.newBuilder()
                        .uri(URI.create(baseUrl + "/actuator/prometheus"))
                        .header("X-API-Key", API_KEY)
                        .header("Authorization", "Bearer " + adminToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        Files.writeString(outDir.resolve("prometheus-after-" + scenario + ".txt"), scrape.body(), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("manifest-" + scenario + ".json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("results-" + scenario + ".json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(results), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("k6-version.txt"), "k6 v0.54.0 (windows/amd64)\n", StandardCharsets.UTF_8);

        assertTrue(chunkCount > 0, "语料入库后应有 chunk");
        assertTrue(allGatesPass, "存在未达 D-08 冻结阈值的轮次，详见 results-" + scenario + ".json");
    }

    private static Map<String, Object> thresholds() {
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("errorRateMax", 0.01);
        t.put("search", Map.of(1, List.of(300, 600), 5, List.of(600, 1200), 10, List.of(1200, 2400)));
        t.put("ask", Map.of(1, List.of(1000, 2000), 5, List.of(2000, 4000), 10, List.of(4000, 8000)));
        t.put("note", "P95/P99 单位 ms，按 D-08 冻结；任一轮超限即该档 gate 失败");
        return t;
    }

    private static boolean roundPass(String scenario, int tier, double errorRate, double p95, double p99) {
        Map<Integer, List<Integer>> limits = scenario.equals("search")
                ? Map.of(1, List.of(300, 600), 5, List.of(600, 1200), 10, List.of(1200, 2400))
                : Map.of(1, List.of(1000, 2000), 5, List.of(2000, 4000), 10, List.of(4000, 8000));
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
                double value = data.path("value").asDouble();
                String status = data.path("tags").path("status").asText("0");
                samples.add(new Sample(ts, value, status));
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
        int rank = (int) Math.ceil(p * n);
        rank = Math.max(1, Math.min(n, rank));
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
