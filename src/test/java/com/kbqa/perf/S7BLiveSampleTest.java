package com.kbqa.perf;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.user.JwtUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * S7-B LIVE 小样本：D-08 §4.2 冻结（5 题 1 轮 + 1 预热丢弃、1 VU 串行、预算 ≤1.00 元、安全线 0.80 元）。
 * 默认跳过；需 -Ds7.live=true 且环境变量 DEEPSEEK_API_KEY 已配置（只检查存在性，不打印/落盘）。
 */
@EnabledIfSystemProperty(named = "s7.live", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=${DEEPSEEK_API_KEY:}",
        "spring.ai.openai.base-url=${DEEPSEEK_BASE_URL:https://api.deepseek.com}",
        "spring.ai.openai.chat.model=deepseek-v4-pro",
        "spring.ai.openai.chat.options.temperature=0",
        "spring.ai.openai.chat.options.max-tokens=512",
        "agent.storage.vector-store=memory",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7-live-api-key",
        "agent.security.rate-limit-per-minute=10000",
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
        "agent.gateway.routes.kb_qa.primary=deepseek-v4-pro",
        "agent.gateway.routes.kb_qa.fallbacks=deepseek-v4-flash",
        "agent.gateway.pricing.models[deepseek-v4-pro].prompt-per-million=9000000",
        "agent.gateway.pricing.models[deepseek-v4-pro].completion-per-million=27000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].prompt-per-million=2000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].completion-per-million=8000000",
        "management.endpoints.web.exposure.include=health,info,metrics,prometheus",
        "management.prometheus.metrics.export.enabled=true",
        "logging.level.com.kbqa.observability.http=WARN",
        "logging.level.com.kbqa.observability.qa=WARN",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=" +
                "org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S7BLiveSampleTest {

    private static final String API_KEY = "s7-live-api-key";
    private static final long BUDGET_MICROS = 1_000_000L;
    private static final long SAFETY_STOP_MICROS = 800_000L;
    private static final long SINGLE_REQUEST_MAX_MICROS = 200_000L;

    @LocalServerPort
    int port;
    @Autowired
    KnowledgeBaseService kb;
    @Autowired
    PermissionService permissions;
    @Autowired
    JwtUtil jwtUtil;
    @Autowired
    LlmUsageRecordRepository usageRepo;
    @Autowired
    ObjectMapper objectMapper;

    @Test
    void runLiveSmallSample() throws Exception {
        String key = System.getenv("DEEPSEEK_API_KEY");
        if (key == null || key.isBlank()) {
            fail("未设置 DEEPSEEK_API_KEY，不能发起已授权 LIVE 调用");
        }
        Path outDir = Path.of(System.getProperty("s7.live.out", "docs/kbqa-optimization-v1/evidence/s7-b"));
        Files.createDirectories(outDir.resolve("live"));

        String spaceId = kb.createSpace("S7 LIVE 小样本 " + UUID.randomUUID().toString().substring(0, 8),
                "S7 synthetic live sample", "private", null).getId();
        String readerId = "s7-live-reader";
        permissions.addMember(spaceId, readerId, "reader");
        JsonNode manifestDocs = objectMapper.readTree(Files.readString(
                Path.of("docs", "kbqa-optimization-v1", "data", "corpus-manifest.json"), StandardCharsets.UTF_8));
        for (JsonNode doc : manifestDocs.path("documents")) {
            Path file = Path.of(doc.path("path").asText());
            MockMultipartFile multipart = new MockMultipartFile("file",
                    file.getFileName().toString(), "text/markdown", Files.readAllBytes(file));
            kb.uploadDocument(spaceId, multipart);
        }
        JsonNode questions = objectMapper.readTree(Files.readString(
                Path.of("scripts", "performance", "questions-s7.json"), StandardCharsets.UTF_8));
        String token = jwtUtil.generateToken(readerId, readerId, "user");
        HttpClient http = HttpClient.newHttpClient();
        long spentMicros = 0L;
        List<Map<String, Object>> samples = new ArrayList<>();
        List<Map<String, Object>> warmups = new ArrayList<>();
        boolean costUnknownAny = false;
        boolean budgetExceeded = false;

        // 1 次预热（不计入延迟，费用计入），随后 5 道固定题
        for (int i = -1; i < 5; i++) {
            if (spentMicros + SINGLE_REQUEST_MAX_MICROS > SAFETY_STOP_MICROS) {
                budgetExceeded = true;
                break;
            }
            String requestId = "s7-live-" + (i + 1) + "-" + UUID.randomUUID();
            String question = questions.get(Math.max(0, i)).path("question").asText();
            String body = objectMapper.writeValueAsString(Map.of(
                    "question", question,
                    "conversationId", "s7-live-conv-" + UUID.randomUUID()));
            long start = System.nanoTime();
            HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                            .uri(URI.create("http://127.0.0.1:" + port + "/api/kb/spaces/" + spaceId + "/ask"))
                            .header("X-API-Key", API_KEY)
                            .header("Authorization", "Bearer " + token)
                            .header("X-Request-Id", requestId)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            long latencyMs = (System.nanoTime() - start) / 1_000_000L;
            JsonNode result = objectMapper.readTree(resp.body());
            long caseCost = 0L;
            int promptTokens = 0;
            int completionTokens = 0;
            String model = "none";
            int usageCount = 0;
            for (LlmUsageRecord usage : usageRepo.findAll()) {
                if (usage.getTraceId() != null && usage.getTraceId().startsWith(requestId + ":llm-")) {
                    usageCount++;
                    caseCost += usage.getCostMicros();
                    promptTokens += usage.getPromptTokens();
                    completionTokens += usage.getCompletionTokens();
                    model = usage.getModelId();
                    if (Boolean.TRUE.equals(usage.getCostUnknown())) {
                        costUnknownAny = true;
                    }
                }
            }
            if (usageCount == 0) {
                // 异常/降级无用量时也必须阻断预算：按单请求上限记账并明确记录
                caseCost = SINGLE_REQUEST_MAX_MICROS;
                costUnknownAny = true;
            }
            spentMicros += caseCost;
            Map<String, Object> sample = new LinkedHashMap<>();
            sample.put("seq", i);
            sample.put("questionId", questions.get(Math.max(0, i)).path("id").asText());
            sample.put("httpStatus", resp.statusCode());
            sample.put("qaStatus", result.path("status").asText(""));
            sample.put("qaStatusReason", result.path("statusReason").asText(""));
            sample.put("latencyMs", latencyMs);
            sample.put("model", model);
            sample.put("promptTokens", promptTokens);
            sample.put("completionTokens", completionTokens);
            sample.put("costMicros", caseCost);
            sample.put("usageRecords", usageCount);
            sample.put("citations", result.path("citations").size());
            if (i < 0) {
                sample.put("warmupDiscarded", true);
                warmups.add(sample);
            } else {
                samples.add(sample);
            }
            if (caseCost > SINGLE_REQUEST_MAX_MICROS) {
                costUnknownAny = true;
            }
        }

        List<Double> measuredLatencies = samples.stream()
                .map(s -> ((Number) s.get("latencyMs")).doubleValue()).sorted().toList();
        long httpErrors = samples.stream().filter(s -> ((Number) s.get("httpStatus")).intValue() != 200).count();
        double errorRate = samples.isEmpty() ? 1.0 : (double) httpErrors / samples.size();
        double p50 = nearestRank(measuredLatencies, 0.50);
        double p95 = nearestRank(measuredLatencies, 0.95);
        long measuredCost = samples.stream().mapToLong(s -> ((Number) s.get("costMicros")).longValue()).sum();
        long warmupCost = warmups.stream().mapToLong(s -> ((Number) s.get("costMicros")).longValue()).sum();

        Map<String, Object> manifest = new LinkedHashMap<>();
        manifest.put("runId", "s7-live-" + UUID.randomUUID().toString().substring(0, 8));
        manifest.put("scenario", "live-small");
        manifest.put("gitSha", "c91164d+worktree");
        manifest.put("corpusDocs", 16);
        manifest.put("spaceMasked", "m-" + Integer.toHexString(spaceId.hashCode()));
        manifest.put("questionIds", List.of("bag-001", "bag-002", "bag-003", "bag-004", "bag-005"));
        manifest.put("retrievalMode", kb.retrievalMode());
        manifest.put("rerankMode", kb.rerankMode());
        manifest.put("chunking", "legacy");
        manifest.put("models", List.of("deepseek-v4-pro", "deepseek-v4-flash"));
        manifest.put("route", "kb_qa primary=deepseek-v4-pro fallbacks=deepseek-v4-flash");
        manifest.put("temperature", 0);
        manifest.put("maxTokens", 512);
        manifest.put("concurrency", 1);
        manifest.put("warmupRequests", 1);
        manifest.put("measuredRequests", 5);
        manifest.put("budgetMicros", BUDGET_MICROS);
        manifest.put("safetyStopMicros", SAFETY_STOP_MICROS);
        manifest.put("singleRequestMaxMicros", SINGLE_REQUEST_MAX_MICROS);
        manifest.put("endedAt", Instant.now().toString());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("manifest", manifest);
        summary.put("spentMicrosTotal", spentMicros);
        summary.put("spentCnyTotal", spentMicros / 1_000_000.0);
        summary.put("measuredCostMicros", measuredCost);
        summary.put("warmupCostMicros", warmupCost);
        summary.put("httpErrors", httpErrors);
        summary.put("errorRate", errorRate);
        summary.put("p50Ms", p50);
        summary.put("p95Ms", p95);
        summary.put("samples", samples);
        summary.put("warmups", warmups);
        summary.put("costUnknownAny", costUnknownAny);
        summary.put("budgetExceededBeforeStart", budgetExceeded);
        summary.put("gatePass", !costUnknownAny && !budgetExceeded && samples.size() == 5
                && errorRate <= 0.20 && spentMicros <= BUDGET_MICROS);

        Files.writeString(outDir.resolve("live").resolve("manifest-live.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(manifest), StandardCharsets.UTF_8);
        Files.writeString(outDir.resolve("live").resolve("live-summary.json"),
                objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(summary), StandardCharsets.UTF_8);

        System.out.println("[S7-B-LIVE] spentMicros=" + spentMicros + " measuredCostMicros=" + measuredCost
                + " warmupCostMicros=" + warmupCost + " errorRate=" + String.format(Locale.ROOT, "%.2f", errorRate)
                + " p50Ms=" + String.format(Locale.ROOT, "%.1f", p50)
                + " p95Ms=" + String.format(Locale.ROOT, "%.1f", p95)
                + " gatePass=" + summary.get("gatePass"));

        assertEquals5Samples(samples);
        assertFalse(costUnknownAny, "存在未知单价/缺用量记录，成本不可对账");
        assertTrue(spentMicros <= BUDGET_MICROS, "LIVE 小样本花费 " + spentMicros + " 微元超过 1.00 元上限");
        assertTrue(errorRate <= 0.20, "LIVE 小样本错误率 " + errorRate + " 超过 20%");
        assertTrue((Boolean) summary.get("gatePass"), "LIVE 小样本冻结阈值未通过，详见 live-summary.json");
    }

    private static void assertEquals5Samples(List<Map<String, Object>> samples) {
        if (samples.size() != 5) {
            fail("LIVE 小样本未完成 5 个测量请求：" + samples.size() + "（可能是预算安全线提前停止，结果已保存）");
        }
    }

    private static double nearestRank(List<Double> sortedAscending, double p) {
        int n = sortedAscending.size();
        if (n == 0) {
            return Double.NaN;
        }
        int rank = Math.max(1, Math.min(n, (int) Math.ceil(p * n)));
        return sortedAscending.get(rank - 1);
    }
}
