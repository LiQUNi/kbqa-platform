package com.kbqa.observability;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.SemanticCache;
import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.user.JwtUtil;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S7-A：真实 HTTP 入口 → 安全过滤 → KbQaController → KbQaService → ModelGatewayImpl → 本地 OpenAI 兼容 stub。
 *
 * <p>验证 S7-AC-01/02 的当前批次子断言：requestId 贯通 trace/用量/HTTP 日志、脱敏且无 PII/凭据、
 * 分阶段指标与 Prometheus 可抓取、标签不含高基数用户/空间/问题。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=s7-stub-placeholder",
        "spring.ai.openai.chat.model=deepseek-v4-flash",
        "spring.ai.openai.chat.options.max-tokens=256",
        "agent.storage.vector-store=memory",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7-test-api-key",
        "agent.security.rate-limit-per-minute=10000",
        "agent.kb.chunking=legacy",
        "agent.kb.retrieval.mode=bm25",
        "agent.gateway.enabled=true",
        "agent.gateway.metering-enabled=true",
        "agent.gateway.metrics-enabled=true",
        "agent.gateway.cache.enabled=true",
        "agent.gateway.prompt-store-enabled=false",
        "agent.gateway.quota.user-daily-tokens=1000000",
        "agent.gateway.quota.space-daily-tokens=10000000",
        "agent.gateway.routes.kb_qa.primary=deepseek-v4-flash",
        "agent.gateway.routes.kb_qa.fallbacks=",
        "agent.gateway.pricing.models[deepseek-v4-flash].prompt-per-million=2000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].completion-per-million=8000000",
        "management.endpoints.web.exposure.include=health,info,metrics,prometheus",
        "management.prometheus.metrics.export.enabled=true",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=" +
                "org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S7ATraceObservabilityTest {

    private static final String API_KEY = "s7-test-api-key";
    private static final String STUB_ANSWER =
            "机密数据禁止上传到公共网盘、个人邮箱或未经批准的外部大模型服务 [1]。";
    private static final HttpServer STUB = startStub();

    @DynamicPropertySource
    static void stubProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url",
                () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    @AfterAll
    static void stopStub() {
        STUB.stop(0);
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                byte[] requestBody = exchange.getRequestBody().readAllBytes();
                String model = "deepseek-v4-flash";
                String requestJson = new String(requestBody, StandardCharsets.UTF_8);
                int idx = requestJson.indexOf("\"model\":\"");
                if (idx >= 0) {
                    int start = idx + "\"model\":\"".length();
                    int end = requestJson.indexOf('"', start);
                    if (end > start) {
                        model = requestJson.substring(start, end);
                    }
                }
                String response = "{\"id\":\"chatcmpl-s7-stub\",\"object\":\"chat.completion\",\"created\":1,"
                        + "\"model\":\"" + model + "\",\"choices\":[{\"index\":0,\"message\":"
                        + "{\"role\":\"assistant\",\"content\":\"" + STUB_ANSWER + "\"},\"finish_reason\":\"stop\"}],"
                        + "\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":30,\"total_tokens\":130}}";
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("无法启动本地 OpenAI stub", e);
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
    LlmUsageRecordRepository usageRepo;
    @Autowired
    GatewayProperties gatewayProperties;
    @Autowired
    ObjectMapper objectMapper;
    @Autowired
    io.micrometer.core.instrument.MeterRegistry meterRegistry;

    private final HttpClient http = HttpClient.newHttpClient();
    private Logger qaLog;
    private Logger httpLog;
    private ListAppender<ILoggingEvent> qaAppender;
    private ListAppender<ILoggingEvent> httpAppender;
    private String spaceId;
    private String userId;
    private String conversationId;

    @TestConfiguration
    static class TestBeans {
        /** 测试替身：仅用于让网关走缓存 lookup 路径以产生缓存指标，不代替 S6 真实缓存校准。 */
        @Bean
        SemanticCache inMemoryCacheProbe() {
            return new SemanticCache() {
                @Override
                public Optional<CachedAnswer> lookup(String spaceId, String question, String modelId,
                                                     String promptKey, Integer promptVersion, String cacheScope) {
                    return Optional.empty();
                }

                @Override
                public void store(String spaceId, String question, String modelId, String answer,
                                  String promptKey, Integer promptVersion, String cacheScope) {
                }
            };
        }
    }

    @BeforeEach
    void setUp() throws Exception {
        spaceId = kb.createSpace("S7 合成空间 " + UUID.randomUUID(), "synthetic", "private", null).getId();
        userId = "s7-reader-" + UUID.randomUUID();
        conversationId = "s7-conv-" + UUID.randomUUID();
        permissions.addMember(spaceId, userId, "reader");
        MockMultipartFile file = new MockMultipartFile("file", "synthetic-policy.txt", "text/plain",
                "机密数据禁止上传到公共网盘、个人邮箱或未经批准的外部大模型服务。本文件为合成测试资料。"
                        .getBytes(StandardCharsets.UTF_8));
        kb.uploadDocument(spaceId, file);

        qaLog = (Logger) LoggerFactory.getLogger("com.kbqa.observability.qa");
        httpLog = (Logger) LoggerFactory.getLogger("com.kbqa.observability.http");
        qaAppender = new ListAppender<>();
        httpAppender = new ListAppender<>();
        qaAppender.start();
        httpAppender.start();
        qaLog.addAppender(qaAppender);
        httpLog.addAppender(httpAppender);
    }

    @Test
    void traceLinksRequestQueryPromptModelCacheEvidenceWithoutLeakingRawIdsOrContent() throws Exception {
        String requestId = "s7-trace-req-001";
        String question = "机密数据可以上传到公共网盘吗？";
        HttpResponse<String> response = ask(requestId, question);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals(requestId, response.headers().firstValue("X-Request-Id").orElse(null));

        JsonNode body = objectMapper.readTree(response.body());
        assertEquals(requestId, body.path("requestId").asText());
        assertTrue(body.path("queryId").asText().startsWith("q-"));

        // 1) trace 日志：同 requestId 串联、包含 queryId/阶段/证据/Prompt/模型/缓存状态
        List<String> qaLines = qaAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        String trace = qaLines.stream().filter(line -> line.contains("\"event\":\"qa_trace\""))
                .reduce((a, b) -> b).orElseThrow(() -> new AssertionError("未找到 qa_trace 日志: " + qaLines));
        assertTrue(trace.contains("\"requestId\":\"" + requestId + "\""), trace);
        assertTrue(trace.contains("\"queryId\":\"" + body.path("queryId").asText() + "\""), trace);
        assertTrue(trace.contains("\"messageId\":\"" + body.path("messageId").asText() + "\""), trace);
        assertTrue(trace.contains("\"status\":\"" + body.path("status").asText() + "\""), trace);
        assertTrue(trace.contains("\"stagesMs\":{"), trace);
        assertTrue(trace.contains("\"prompt\":{\"key\":\"kb_qa_plain\""), trace);
        assertTrue(trace.contains("\"model\":{\"id\":\"deepseek-v4-flash\",\"routeType\":\"PRIMARY\",\"cacheHit\":false"),
                trace);
        assertTrue(trace.contains("\"candidates\":[{\"chunkId\":\""), trace);
        assertTrue(trace.contains("\"mode\":\"bm25\""), trace);
        assertTrue(trace.contains("\"userMasked\":\"m-"), trace);
        assertTrue(trace.contains("\"spaceMasked\":\"m-"), trace);

        // 2) 隐私：trace 与访问日志不含原始 user/space/conversation ID、问题、答案、密钥
        String combined = qaLines.stream().reduce("", (a, b) -> a + "\n" + b);
        for (String forbidden : List.of(userId, spaceId, conversationId, question, STUB_ANSWER, API_KEY)) {
            assertFalse(combined.contains(forbidden), "日志泄漏原文: " + forbidden);
        }
        List<String> httpLines = httpAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        String joinedHttp = httpLines.stream().reduce("", (a, b) -> a + "\n" + b);
        assertTrue(joinedHttp.contains("\"requestId\":\"" + requestId + "\""), joinedHttp);
        assertTrue(joinedHttp.contains("\"route\":\"/api/kb/spaces/{spaceId}/ask\""), joinedHttp);
        assertFalse(joinedHttp.contains(spaceId));
        assertFalse(joinedHttp.contains(question));
        assertFalse(joinedHttp.contains("Bearer"));

        // 3) 用量记录：traceId 以 requestId 前缀关联；未知单价不写 0 的规则由既有 S6 测试覆盖
        List<LlmUsageRecord> records = usageRepo.findAll();
        LlmUsageRecord linked = records.stream()
                .filter(r -> r.getTraceId() != null && r.getTraceId().startsWith(requestId + ":llm-"))
                .findFirst().orElse(null);
        assertNotNull(linked, "未找到与 requestId 关联的用量记录");
        assertEquals("deepseek-v4-flash", linked.getModelId());
        assertFalse(Boolean.TRUE.equals(linked.getCostUnknown()), "已配置单价不应记为 costUnknown");

        // 4) Prometheus 抓取：自定义指标存在，标签不含高基数 ID/问题
        assertEquals("io.micrometer.prometheusmetrics.PrometheusMeterRegistry",
                meterRegistry.getClass().getName(), "测试上下文必须装配 PrometheusMeterRegistry");
        String adminToken = jwtUtil.generateToken("s7-admin", "s7-admin", "admin");
        HttpResponse<String> scrape = http.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + "/actuator/prometheus"))
                        .header("X-API-Key", API_KEY)
                        .header("Authorization", "Bearer " + adminToken)
                        .GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, scrape.statusCode(), scrape.body());
        String metrics = scrape.body();
        for (String metric : List.of("kbqa_request_total", "kbqa_request_duration_seconds",
                "llm_call_total", "llm_call_duration_seconds", "llm_token_total",
                "llm_cost_micros_total", "semantic_cache_total", "kb_index_job_total",
                "http_server_requests_seconds")) {
            assertTrue(metrics.contains(metric), "Prometheus 缺少指标: " + metric);
        }
        assertTrue(metrics.contains("kbqa_request_total{"), metrics.lines()
                .filter(line -> line.startsWith("kbqa_request_total")).findFirst().orElse(""));
        assertTrue(metrics.contains("stage=\"total\""), "缺少分阶段 total 指标");
        // 网关对 KB_QA 的 userPrompt 是拼了资料边界的完整 prompt（含“不得/不”），按 D-07 敏感条件会走 skipped_sensitive；
        // 这是当前真实行为（见 S7-A 报告残余发现），因此断言 skipped_sensitive 而非 miss。
        assertTrue(metrics.contains("result=\"skipped_sensitive\""), "缺少缓存跳过指标");
        assertTrue(metrics.contains("status=\"succeeded\""), "缺少索引任务指标");
        assertFalse(metrics.contains(conversationId), "指标出现高基数会话 ID");
        assertFalse(metrics.contains(userId), "指标出现高基数用户 ID");
        assertFalse(metrics.contains(spaceId), "指标出现高基数空间 ID");
        assertFalse(metrics.contains(question), "指标出现原始问题文本");
        assertFalse(metrics.contains("s7-reader"), "指标出现用户名");

        writeEvidence(qaLines, httpLines, trace, metrics);
    }

    private static void writeEvidence(List<String> qaLines, List<String> httpLines,
                                      String trace, String metrics) {
        String out = System.getProperty("s7.a.out");
        if (out == null || out.isBlank()) {
            return;
        }
        try {
            java.nio.file.Path dir = java.nio.file.Path.of(out);
            java.nio.file.Files.createDirectories(dir);
            java.nio.file.Files.writeString(dir.resolve("trace-sample.jsonl"),
                    String.join("\n", qaLines) + "\n", StandardCharsets.UTF_8);
            java.nio.file.Files.writeString(dir.resolve("http-access-log.jsonl"),
                    String.join("\n", httpLines) + "\n", StandardCharsets.UTF_8);
            java.nio.file.Files.writeString(dir.resolve("qa-trace-one-line.json"),
                    trace + "\n", StandardCharsets.UTF_8);
            java.nio.file.Files.writeString(dir.resolve("prometheus-metrics.txt"),
                    metrics, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("写出 S7-A 证据失败", e);
        }
    }

    @Test
    void invalidRequestIdIsNotEchoedAndGeneratedIdIsTraceable() throws Exception {
        String rawInvalid = "bad id with spaces";
        HttpResponse<String> first = ask(rawInvalid, "机密数据可以上传到公共网盘吗？");
        assertEquals(200, first.statusCode(), first.body());
        String generated = first.headers().firstValue("X-Request-Id").orElse("");
        assertTrue(generated.matches("req-[0-9a-f\\-]{36}"), "非法 requestId 应被替换为生成值: " + generated);
        assertNotEquals(rawInvalid, generated);

        String secondRequestId = "s7-trace-req-002";
        HttpResponse<String> second = ask(secondRequestId, "机密数据可以上传到公共网盘吗？");
        assertEquals(200, second.statusCode(), second.body());
        assertEquals(secondRequestId, second.headers().firstValue("X-Request-Id").orElse(null));

        List<String> qaLines = qaAppender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertTrue(qaLines.stream().anyMatch(line -> line.contains("\"requestId\":\"" + generated + "\"")));
        assertTrue(qaLines.stream().anyMatch(line -> line.contains("\"requestId\":\"" + secondRequestId + "\"")));
        assertFalse(qaLines.stream().anyMatch(line -> line.contains(rawInvalid)));
    }

    private HttpResponse<String> ask(String requestId, String question) throws Exception {
        String body = objectMapper.writeValueAsString(java.util.Map.of(
                "question", question, "conversationId", conversationId));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/kb/spaces/" + spaceId + "/ask"))
                .header("X-API-Key", API_KEY)
                .header("Authorization", "Bearer " + jwtUtil.generateToken(userId, userId, "user"))
                .header("X-Request-Id", requestId)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
