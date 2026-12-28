package com.kbqa.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.GatewayProperties;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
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

import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * S7-C 故障演示 + 看板查询实测：本地 stub 注入主模型故障/全模型故障，由真实 Prometheus 抓取应用指标，
 * 再用看板同一组 PromQL 经 Prometheus HTTP API 查询并落盘证据（不冒充 Grafana UI 截图）。
 * 默认跳过；需 -Ds7.fault=true 且本机存在 S7-B 下载的 Prometheus 二进制。
 */
@EnabledIfSystemProperty(named = "s7.fault", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=s7-fault-placeholder",
        "spring.ai.openai.chat.model=deepseek-v4-pro",
        "spring.ai.openai.chat.options.max-tokens=128",
        "agent.storage.vector-store=memory",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7-fault-api-key",
        "agent.security.rate-limit-per-minute=10000",
        "spring.datasource.hikari.maximum-pool-size=24",
        "agent.kb.chunking=legacy",
        "agent.kb.retrieval.mode=bm25",
        "agent.gateway.enabled=true",
        "agent.gateway.metering-enabled=true",
        "agent.gateway.metrics-enabled=true",
        "agent.gateway.cache.enabled=false",
        "agent.gateway.prompt-store-enabled=false",
        "agent.gateway.quota.user-daily-tokens=1000000",
        "agent.gateway.quota.space-daily-tokens=10000000",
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
class S7CFaultMetricsTest {

    private static final String API_KEY = "s7-fault-api-key";
    private static final String STUB_ANSWER = "根据资料，禁止上传机密数据到公共网盘 [1]。";
    private static volatile String modelMode = "ok";
    private static final HttpServer STUB = startStub();

    @DynamicPropertySource
    static void stubProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                String requestJson = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                String path = exchange.getRequestURI().getPath();
                boolean failing = path.contains("chat") && ("all-fail".equals(modelMode)
                        || ("primary-fail".equals(modelMode) && requestJson.contains("deepseek-v4-pro")));
                int status = failing ? 500 : 200;
                String body;
                if (failing) {
                    body = "{\"error\":{\"message\":\"s7 stub injected failure\",\"type\":\"server_error\"}}";
                } else if (path.contains("embedding")) {
                    body = "{\"object\":\"list\",\"data\":[{\"object\":\"embedding\",\"index\":0,"
                            + "\"embedding\":[0.1,0.2,0.3,0.4,0.5,0.6,0.7,0.8]}],"
                            + "\"model\":\"s7-stub-embedding\",\"usage\":{\"prompt_tokens\":5,\"total_tokens\":5}}";
                } else {
                    body = "{\"id\":\"chatcmpl-s7-fault\",\"object\":\"chat.completion\",\"created\":1,"
                            + "\"model\":\"deepseek-v4-flash\",\"choices\":[{\"index\":0,\"message\":"
                            + "{\"role\":\"assistant\",\"content\":\"" + STUB_ANSWER + "\"},\"finish_reason\":\"stop\"}],"
                            + "\"usage\":{\"prompt_tokens\":90,\"completion_tokens\":20,\"total_tokens\":110}}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("无法启动故障演示 stub", e);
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

    @Test
    void faultDemoAndDashboardQueriesViaPrometheus() throws Exception {
        Path promExe = Path.of("target", "tools", "prometheus",
                "prometheus-2.55.1.windows-amd64", "prometheus.exe");
        if (!Files.exists(promExe)) {
            fail("缺少 Prometheus 二进制：" + promExe.toAbsolutePath());
        }
        Path work = Path.of("target", "s7c-prom");
        Files.createDirectories(work);
        String token = jwtUtil.generateToken("s7-fault-reader", "s7-fault-reader", "user");
        String adminToken = jwtUtil.generateToken("s7-fault-admin", "s7-fault-admin", "admin");
        Files.writeString(work.resolve("admin.jwt"), adminToken, StandardCharsets.UTF_8);

        String spaceId = kb.createSpace("S7 故障演示 " + UUID.randomUUID().toString().substring(0, 8),
                "s7 synthetic fault", "private", null).getId();
        permissions.addMember(spaceId, "s7-fault-reader", "reader");
        MockMultipartFile file = new MockMultipartFile("file", "fault-policy.txt", "text/plain",
                "机密数据禁止上传到公共网盘、个人邮箱或未经批准的外部大模型服务 [S7 合成资料]。"
                        .getBytes(StandardCharsets.UTF_8));
        kb.uploadDocument(spaceId, file);

        int promPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            promPort = socket.getLocalPort();
        }
        String cfg = "global:\n"
                + "  scrape_interval: 1s\n"
                + "  evaluation_interval: 1s\n"
                + "scrape_configs:\n"
                + "  - job_name: kbqa\n"
                + "    metrics_path: /actuator/prometheus\n"
                + "    authorization:\n"
                + "      type: Bearer\n"
                + "      credentials_file: " + work.resolve("admin.jwt").toAbsolutePath().toString().replace('\\', '/') + "\n"
                + "    static_configs:\n"
                + "      - targets: ['127.0.0.1:" + port + "']\n";
        Files.writeString(work.resolve("prometheus.yml"), cfg, StandardCharsets.UTF_8);
        Path data = work.resolve("data");
        Process prom = new ProcessBuilder(promExe.toAbsolutePath().toString(),
                "--config.file=" + work.resolve("prometheus.yml").toAbsolutePath(),
                "--storage.tsdb.path=" + data.toAbsolutePath(),
                "--web.listen-address=127.0.0.1:" + promPort)
                .redirectErrorStream(true)
                .redirectOutput(work.resolve("prometheus.log").toFile())
                .start();
        HttpClient http = HttpClient.newHttpClient();
        List<Map<String, Object>> events = new ArrayList<>();
        try {
            waitReady(http, promPort, 40);
            // 等目标抓取成功
            boolean up = false;
            for (int i = 0; i < 20 && !up; i++) {
                Thread.sleep(1000);
                JsonNode targets = getJson(http, "http://127.0.0.1:" + promPort + "/api/v1/targets");
                for (JsonNode t : targets.path("data").path("activeTargets")) {
                    if (t.path("health").asText().equals("up")) {
                        up = true;
                    }
                }
            }
            assertTrue(up, "Prometheus 未能成功抓取应用 /actuator/prometheus");

            // 正常请求
            modelMode = "ok";
            events.add(ask(http, spaceId, token, "fault-ok-1", "正常阶段：机密数据可以上传到公共网盘吗？"));
            Thread.sleep(2500);
            // 主模型故障 → 备用降级
            modelMode = "primary-fail";
            events.add(ask(http, spaceId, token, "fault-primary-1", "主模型故障：机密数据可以上传到公共网盘吗？"));
            Thread.sleep(3000);
            // 全模型故障 → 降级回答/错误
            modelMode = "all-fail";
            events.add(ask(http, spaceId, token, "fault-all-1", "全模型故障：机密数据可以上传到公共网盘吗？"));
            Thread.sleep(3500);
            // 恢复
            modelMode = "ok";
            events.add(ask(http, spaceId, token, "fault-recover-1", "恢复阶段：机密数据可以上传到公共网盘吗？"));
            Thread.sleep(3000);

            Map<String, String> panels = new LinkedHashMap<>();
            panels.put("request_rate_5m", "sum(rate(kbqa_request_total[5m]))");
            panels.put("request_status_distribution", "sum by (status, reason) (increase(kbqa_request_total[5m]))");
            panels.put("error_ratio", "sum(rate(kbqa_request_total{status=\"ERROR\"}[5m])) / clamp_min(sum(rate(kbqa_request_total[5m])), 1e-9)");
            panels.put("stage_avg_seconds", "sum by (stage) (rate(kbqa_request_duration_seconds_sum[5m])) / clamp_min(sum by (stage) (rate(kbqa_request_duration_seconds_count[5m])), 1e-9)");
            panels.put("llm_call_by_outcome", "sum by (model, outcome) (increase(llm_call_total[5m]))");
            // D-2：increase() 看不到窗口内新建序列的初始值，降级是否发生要看累计计数本身
            panels.put("llm_call_counter_snapshot", "sum by (model, outcome) (llm_call_total)");
            panels.put("llm_fallback_total", "sum(increase(llm_fallback_total[5m]))");
            panels.put("llm_token_rate", "sum by (type) (rate(llm_token_total[5m]))");
            panels.put("llm_cost_micros_rate", "sum(rate(llm_cost_micros_total[5m]))");
            panels.put("semantic_cache_total", "sum by (result) (increase(semantic_cache_total[5m]))");
            panels.put("index_job_total", "sum by (status) (increase(kb_index_job_total[5m]))");
            panels.put("http_requests_rate", "sum by (uri, status) (rate(http_server_requests_seconds_count{uri=\"/api/kb/spaces/{spaceId}/ask\"}[5m]))");
            panels.put("jvm_heap_used", "sum(jvm_memory_used_bytes{area=\"heap\"})");
            panels.put("process_cpu_usage", "process_cpu_usage");

            List<Map<String, Object>> queryResults = new ArrayList<>();
            for (Map.Entry<String, String> panel : panels.entrySet()) {
                String url = "http://127.0.0.1:" + promPort + "/api/v1/query?query="
                        + URLEncoder.encode(panel.getValue(), StandardCharsets.UTF_8);
                JsonNode res = getJson(http, url);
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("panel", panel.getKey());
                row.put("query", panel.getValue());
                row.put("status", res.path("status").asText());
                List<Map<String, Object>> metrics = new ArrayList<>();
                for (JsonNode item : res.path("data").path("result")) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("labels", objectMapper.convertValue(item.path("metric"), Map.class));
                    m.put("value", item.path("value").path(1).asText());
                    metrics.add(m);
                }
                row.put("result", metrics);
                queryResults.add(row);
            }

            // 故障可观测断言：主模型故障触发 fallback 指标；全模型故障产生 DEGRADED/ERROR 结果
            boolean fallbackSeen = queryResults.stream()
                    .filter(r -> "llm_fallback_total".equals(r.get("panel")))
                    .flatMap(r -> ((List<Map<String, Object>>) r.get("result")).stream())
                    .anyMatch(m -> Double.parseDouble(String.valueOf(m.get("value"))) > 0);
            assertTrue(fallbackSeen, "主模型故障未在 Prometheus 观测到 llm_fallback_total > 0");
            boolean degradedSeen = queryResults.stream()
                    .filter(r -> "llm_call_by_outcome".equals(r.get("panel")))
                    .flatMap(r -> ((List<Map<String, Object>>) r.get("result")).stream())
                    .anyMatch(m -> {
                        Map<?, ?> labels = (Map<?, ?>) m.get("labels");
                        String outcome = String.valueOf(labels.get("outcome"));
                        return ("DEGRADED".equals(outcome) || "ERROR".equals(outcome))
                                && Double.parseDouble(String.valueOf(m.get("value"))) > 0;
                    });
            assertTrue(degradedSeen, "全模型故障未在 Prometheus 观测到 DEGRADED/ERROR");
            // D-2：累计计数必须能单独证明降级发生过（不依赖 increase 的窗口外推）
            boolean degradedCounterSeen = queryResults.stream()
                    .filter(r -> "llm_call_counter_snapshot".equals(r.get("panel")))
                    .flatMap(r -> ((List<Map<String, Object>>) r.get("result")).stream())
                    .anyMatch(m -> {
                        Map<?, ?> labels = (Map<?, ?>) m.get("labels");
                        return "none".equals(String.valueOf(labels.get("model")))
                                && "DEGRADED".equals(String.valueOf(labels.get("outcome")))
                                && Double.parseDouble(String.valueOf(m.get("value"))) >= 1.0;
                    });
            assertTrue(degradedCounterSeen, "全模型故障未在 llm_call_total{model=none,outcome=DEGRADED} 留下计数");
            boolean successSeen = queryResults.stream()
                    .filter(r -> "llm_call_by_outcome".equals(r.get("panel")))
                    .flatMap(r -> ((List<Map<String, Object>>) r.get("result")).stream())
                    .anyMatch(m -> {
                        Map<?, ?> labels = (Map<?, ?>) m.get("labels");
                        return "SUCCESS".equals(String.valueOf(labels.get("outcome")))
                                && Double.parseDouble(String.valueOf(m.get("value"))) > 0;
                    });
            assertTrue(successSeen, "恢复后未观测到成功模型调用");
            assertFalse(queryResults.stream().anyMatch(r -> !"success".equals(r.get("status"))),
                    "存在 Prometheus 查询失败");

            Path outDir = Path.of(System.getProperty("s7.c.out", "docs/kbqa-optimization-v1/evidence/s7-c"));
            Files.createDirectories(outDir);
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("mode", "local stub fault injection + real Prometheus HTTP API PromQL (Grafana UI not run)");
            evidence.put("prometheusVersion", "2.55.1");
            evidence.put("events", events);
            evidence.put("queries", queryResults);
            evidence.put("modelConfig", Map.of("primary", "deepseek-v4-pro", "fallback", "deepseek-v4-flash",
                    "cacheEnabled", gatewayProperties.getCache().isEnabled()));
            Files.writeString(outDir.resolve("fault-and-dashboard-queries.json"),
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(evidence), StandardCharsets.UTF_8);
            System.out.println("[S7-C] fault demo queries saved; events=" + events.size()
                    + " queries=" + queryResults.size()
                    + " fallbackSeen=" + fallbackSeen + " degradedSeen=" + degradedSeen);
        } finally {
            modelMode = "ok";
            prom.destroy();
            if (!prom.waitFor(5, TimeUnit.SECONDS)) {
                prom.destroyForcibly();
            }
            Files.deleteIfExists(work.resolve("admin.jwt"));
            Files.deleteIfExists(work.resolve("prometheus.yml"));
        }
    }

    private Map<String, Object> ask(HttpClient http, String spaceId, String token,
                                    String requestId, String question) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "question", question, "conversationId", "s7-fault-conv-" + UUID.randomUUID()));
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
        JsonNode json = objectMapper.readTree(resp.body());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("requestId", requestId);
        event.put("mode", modelMode);
        event.put("httpStatus", resp.statusCode());
        event.put("qaStatus", json.path("status").asText(""));
        event.put("qaStatusReason", json.path("statusReason").asText(""));
        event.put("latencyMs", latencyMs);
        event.put("answerPrefix", json.path("answer").asText("").substring(0,
                Math.min(40, json.path("answer").asText("").length())));
        return event;
    }

    private static void waitReady(HttpClient http, int promPort, int seconds) throws Exception {
        for (int i = 0; i < seconds; i++) {
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder()
                                .uri(URI.create("http://127.0.0.1:" + promPort + "/-/ready"))
                                .GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // 等待启动
            }
            Thread.sleep(1000);
        }
        fail("Prometheus 未在 " + seconds + "s 内就绪");
    }

    private JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder().uri(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return objectMapper.readTree(r.body());
    }
}
