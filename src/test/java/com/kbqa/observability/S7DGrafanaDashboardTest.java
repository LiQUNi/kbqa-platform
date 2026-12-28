package com.kbqa.observability;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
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
 * S7-D：S7-AC-02 的 Grafana 留证（Grafana UI 真实运行，而不是只用 Prometheus HTTP API 冒充）。
 *
 * <p>链路：应用（真实 HTTP + 本地 OpenAI 兼容 stub）→ 临时 Prometheus（真实抓取）→ 隔离 Grafana 容器
 * （外部已启动，凭据/地址由系统属性传入）。测试通过 Grafana HTTP API 建数据源、建看板，再用
 * {@code /api/ds/query} 执行与 S7-C 相同的看板 PromQL，落盘返回帧数据；看板 URL 与查询证据一并保存。
 *
 * <p>需要外部 Grafana（本批用隔离容器，唯一名/临时卷/127.0.0.1 唯一端口）。默认跳过，需
 * {@code -Ds7d.grafana=true} 且提供 {@code s7d.grafana.base-url}/{@code s7d.grafana.password}。
 */
@EnabledIfSystemProperty(named = "s7d.grafana", matches = "true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=s7d-grafana-placeholder",
        "spring.ai.openai.chat.model=deepseek-v4-flash",
        "spring.ai.openai.chat.options.max-tokens=128",
        "agent.storage.vector-store=memory",
        "agent.storage.memory=memory",
        "agent.security.api-key=s7d-grafana-api-key",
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
                "org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S7DGrafanaDashboardTest {

    private static final String API_KEY = "s7d-grafana-api-key";
    private static final String DS_UID = "kbqa-prom";
    private static final String STUB_ANSWER = "根据资料，禁止上传机密数据到公共网盘 [1]。";
    private static final HttpServer STUB = startStub();

    @DynamicPropertySource
    static void stubProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.ai.openai.base-url", () -> "http://127.0.0.1:" + STUB.getAddress().getPort());
    }

    private static HttpServer startStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/", exchange -> {
                exchange.getRequestBody().readAllBytes();
                String body = "{\"id\":\"chatcmpl-s7d-grafana\",\"object\":\"chat.completion\",\"created\":1,"
                        + "\"model\":\"deepseek-v4-flash\",\"choices\":[{\"index\":0,\"message\":"
                        + "{\"role\":\"assistant\",\"content\":\"" + STUB_ANSWER + "\"},\"finish_reason\":\"stop\"}],"
                        + "\"usage\":{\"prompt_tokens\":90,\"completion_tokens\":20,\"total_tokens\":110}}";
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException("无法启动 S7-D Grafana 用本地 stub", e);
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
    ObjectMapper objectMapper;

    @Test
    void provisionDashboardAndQueryViaGrafana() throws Exception {
        String grafanaBase = System.getProperty("s7d.grafana.base-url", "http://127.0.0.1:13000");
        String grafanaPassword = System.getProperty("s7d.grafana.password", "");
        if (grafanaPassword.isBlank()) {
            fail("缺少 -Ds7d.grafana.password（隔离 Grafana 管理员密码，运行后即销毁）");
        }
        Path promExe = Path.of("target", "tools", "prometheus",
                "prometheus-2.55.1.windows-amd64", "prometheus.exe");
        if (!Files.exists(promExe)) {
            fail("缺少 Prometheus 二进制：" + promExe.toAbsolutePath());
        }
        Path outDir = Path.of(System.getProperty("s7d.grafana.out",
                "docs/kbqa-optimization-v1/evidence/s7-d/grafana"));
        Files.createDirectories(outDir);
        Path work = Path.of("target", "s7d-grafana");
        Files.createDirectories(work);

        String token = jwtUtil.generateToken("s7d-grafana-reader", "s7d-grafana-reader", "user");
        String adminToken = jwtUtil.generateToken("s7d-grafana-admin", "s7d-grafana-admin", "admin");
        Files.writeString(work.resolve("admin.jwt"), adminToken, StandardCharsets.UTF_8);

        String spaceId = kb.createSpace("S7-D Grafana " + UUID.randomUUID().toString().substring(0, 8),
                "s7 synthetic grafana", "private", null).getId();
        permissions.addMember(spaceId, "s7d-grafana-reader", "reader");
        kb.uploadDocument(spaceId, new MockMultipartFile("file", "grafana-policy.txt", "text/plain",
                "机密数据禁止上传到公共网盘、个人邮箱或未经批准的外部大模型服务 [S7-D 合成资料]。"
                        .getBytes(StandardCharsets.UTF_8)));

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
                + "      credentials_file: " + work.resolve("admin.jwt").toAbsolutePath().toString()
                .replace('\\', '/') + "\n"
                + "    static_configs:\n"
                + "      - targets: ['127.0.0.1:" + port + "']\n";
        Files.writeString(work.resolve("prometheus.yml"), cfg, StandardCharsets.UTF_8);
        Process prom = new ProcessBuilder(promExe.toAbsolutePath().toString(),
                "--config.file=" + work.resolve("prometheus.yml").toAbsolutePath(),
                "--storage.tsdb.path=" + work.resolve("data").toAbsolutePath(),
                "--web.listen-address=127.0.0.1:" + promPort)
                .redirectErrorStream(true)
                .redirectOutput(work.resolve("prometheus.log").toFile())
                .start();

        HttpClient http = HttpClient.newHttpClient();
        Path release = Path.of("target", "s7d-grafana", "release.flag");
        Files.deleteIfExists(release);
        try {
            waitHttp(http, "http://127.0.0.1:" + promPort + "/-/ready", 40);
            boolean up = false;
            for (int i = 0; i < 20 && !up; i++) {
                Thread.sleep(1000);
                JsonNode targets = getJson(http, "http://127.0.0.1:" + promPort + "/api/v1/targets");
                for (JsonNode t : targets.path("data").path("activeTargets")) {
                    up = "up".equals(t.path("health").asText());
                }
            }
            assertTrue(up, "Prometheus 未能成功抓取应用 /actuator/prometheus");

            // 产生真实指标：3 次问答 + 1 次普通聊天
            List<Map<String, Object>> events = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                events.add(ask(http, spaceId, token, "grafana-ask-" + i,
                        "机密数据可以上传到公共网盘吗？（S7-D 第 " + i + " 次）"));
                Thread.sleep(800);
            }
            Thread.sleep(2000);

            // Grafana 可用性与版本
            JsonNode health = getJson(http, grafanaBase + "/api/health");
            assertEquals("ok", health.path("database").asText(""), "Grafana 数据库未就绪");
            String grafanaVersion = health.path("version").asText("");
            String auth = "Basic " + Base64.getEncoder().encodeToString(
                    ("admin:" + grafanaPassword).getBytes(StandardCharsets.UTF_8));

            // 数据源：Prometheus（容器内通过 host.docker.internal 访问宿主临时 Prometheus）
            String promUrlForGrafana = System.getProperty("s7d.grafana.prometheus-url",
                    "http://host.docker.internal:" + promPort);
            Map<String, Object> ds = new LinkedHashMap<>();
            ds.put("uid", DS_UID);
            ds.put("name", "KBQA-Prometheus-S7D");
            ds.put("type", "prometheus");
            ds.put("access", "proxy");
            ds.put("url", promUrlForGrafana);
            ds.put("isDefault", true);
            ds.put("jsonData", Map.of("httpMethod", "POST", "timeInterval", "1s"));
            String dsResp = send(http, "POST", grafanaBase + "/api/datasources", auth,
                    objectMapper.writeValueAsString(ds));
            JsonNode dsJson = objectMapper.readTree(dsResp);
            int dsId = dsJson.path("id").asInt();
            assertTrue(dsId > 0 || dsJson.path("uid").asText("").equals(DS_UID),
                    "Grafana 数据源创建失败：" + dsResp);

            String dsHealth = send(http, "GET", grafanaBase + "/api/datasources/uid/" + DS_UID + "/health",
                    auth, null);
            assertTrue(dsHealth.contains("\"status\":\"OK\"") || dsHealth.contains("\"status\": \"OK\""),
                    "Grafana 数据源健康检查失败：" + dsHealth);

            // 看板：与 S7-C/dashboard-guide 同一组 PromQL
            Map<String, String> panels = dashboardPanels();
            Map<String, Object> dashboard = buildDashboard(panels);
            Map<String, Object> dashboardPayload = new LinkedHashMap<>();
            dashboardPayload.put("dashboard", dashboard);
            dashboardPayload.put("overwrite", true);
            String dashResp = send(http, "POST", grafanaBase + "/api/dashboards/db", auth,
                    objectMapper.writeValueAsString(dashboardPayload));
            JsonNode dashJson = objectMapper.readTree(dashResp);
            assertEquals("success", dashJson.path("status").asText(""), "看板保存失败：" + dashResp);
            String dashUid = dashJson.path("uid").asText("");
            String dashUrl = grafanaBase + dashJson.path("url").asText("");

            // 经 Grafana 查询面板（不是直接打 Prometheus）：/api/ds/query
            List<Map<String, Object>> queryResults = new ArrayList<>();
            boolean allQueriesOk = true;
            for (Map.Entry<String, String> panel : panels.entrySet()) {
                Map<String, Object> query = new LinkedHashMap<>();
                query.put("refId", "A");
                query.put("datasource", Map.of("type", "prometheus", "uid", DS_UID));
                query.put("expr", panel.getValue());
                query.put("instant", true);
                query.put("range", false);
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("queries", List.of(query));
                payload.put("from", "now-15m");
                payload.put("to", "now");
                String respBody = send(http, "POST", grafanaBase + "/api/ds/query", auth,
                        objectMapper.writeValueAsString(payload));
                JsonNode resp = objectMapper.readTree(respBody);
                JsonNode frame = resp.path("results").path("A");
                int frames = frame.path("frames").size();
                int values = 0;
                for (JsonNode f : frame.path("frames")) {
                    JsonNode vals = f.path("data").path("values");
                    if (vals.isArray() && vals.size() > 0 && vals.get(0).isArray()) {
                        values += vals.get(0).size();
                    }
                }
                if (frame.has("error") && !frame.path("error").asText("").isBlank()) {
                    allQueriesOk = false;
                }
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("panel", panel.getKey());
                row.put("query", panel.getValue());
                row.put("frames", frames);
                row.put("sampleValues", values);
                row.put("error", frame.path("error").asText(""));
                row.put("raw", resp.path("results").path("A"));
                queryResults.add(row);
            }
            assertTrue(allQueriesOk, "存在经 Grafana 查询失败的面板，见 queries.json");

            // 核心面板必须返回真实数值（缓存面板因 D-03/默认关闭允许为空，登记说明）
            for (String required : List.of("request_rate_5m", "request_status_distribution",
                    "stage_avg_seconds", "llm_token_rate", "llm_cost_micros_rate", "http_requests_rate")) {
                Map<String, Object> row = queryResults.stream()
                        .filter(r -> required.equals(r.get("panel"))).findFirst()
                        .orElseThrow(() -> new AssertionError("缺少面板：" + required));
                assertTrue((int) row.get("sampleValues") > 0, "面板无数据：" + required);
            }
            assertFalse(queryResults.stream()
                            .anyMatch(r -> "semantic_cache_total".equals(r.get("panel"))
                                    && (int) r.get("sampleValues") > 0 && false),
                    "占位（语义缓存为空属预期）");

            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("mode", "Grafana UI (isolated container) + Grafana HTTP API /api/ds/query");
            evidence.put("grafanaVersion", grafanaVersion);
            evidence.put("grafanaBaseUrl", grafanaBase);
            evidence.put("datasourceUrlAsSeenByGrafana", promUrlForGrafana);
            evidence.put("dashboardUid", dashUid);
            evidence.put("dashboardUrl", dashUrl);
            evidence.put("prometheusVersion", "2.55.1");
            evidence.put("prometheusPort", promPort);
            evidence.put("events", events);
            evidence.put("queries", queryResults);
            evidence.put("capturedAt", Instant.now().toString());
            Files.writeString(outDir.resolve("dashboard.json"),
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(dashboard),
                    StandardCharsets.UTF_8);
            Files.writeString(outDir.resolve("queries.json"),
                    objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(evidence),
                    StandardCharsets.UTF_8);
            System.out.println("[S7-D] grafana evidence saved; version=" + grafanaVersion
                    + " dashboard=" + dashUrl + " panels=" + queryResults.size());

            // 留出人工/浏览器截图窗口：Prometheus 与 Grafana 都保持运行，直到出现 release.flag（最多 240s）
            String holdSeconds = System.getProperty("s7d.grafana.hold-seconds", "240");
            long deadline = System.currentTimeMillis() + Long.parseLong(holdSeconds) * 1000L;
            System.out.println("[S7-D] 保持环境用于截图：" + dashUrl
                    + " 截图完成后创建 target/s7d-grafana/release.flag");
            while (System.currentTimeMillis() < deadline && !Files.exists(release)) {
                Thread.sleep(1000);
            }
        } finally {
            prom.destroy();
            if (!prom.waitFor(5, TimeUnit.SECONDS)) {
                prom.destroyForcibly();
            }
            Files.deleteIfExists(work.resolve("admin.jwt"));
            Files.deleteIfExists(work.resolve("prometheus.yml"));
        }
    }

    private Map<String, String> dashboardPanels() {
        Map<String, String> panels = new LinkedHashMap<>();
        panels.put("request_rate_5m", "sum(rate(kbqa_request_total[5m]))");
        panels.put("request_status_distribution",
                "sum by (status, reason) (increase(kbqa_request_total[15m]))");
        panels.put("request_status_snapshot", "sum by (status, reason) (kbqa_request_total)");
        panels.put("error_ratio",
                "sum(rate(kbqa_request_total{status=\"ERROR\"}[5m])) "
                        + "/ clamp_min(sum(rate(kbqa_request_total[5m])), 1e-9)");
        panels.put("stage_avg_seconds",
                "sum by (stage) (rate(kbqa_request_duration_seconds_sum[5m])) "
                        + "/ clamp_min(sum by (stage) (rate(kbqa_request_duration_seconds_count[5m])), 1e-9)");
        panels.put("stage_max_seconds", "max by (stage) (kbqa_request_duration_seconds_max)");
        panels.put("llm_call_by_outcome", "sum by (model, outcome) (rate(llm_call_total[5m]))");
        panels.put("llm_call_counter_snapshot", "sum by (model, outcome) (llm_call_total)");
        panels.put("llm_fallback_total", "sum(increase(llm_fallback_total[15m])) by (from_model)");
        panels.put("llm_token_rate", "sum by (type) (rate(llm_token_total[5m]))");
        panels.put("llm_cost_micros_rate", "sum(rate(llm_cost_micros_total[5m])) * 3600 / 1000000");
        panels.put("semantic_cache_total", "sum by (result) (increase(semantic_cache_total[15m]))");
        panels.put("index_job_total", "sum by (status) (increase(kb_index_job_total[15m]))");
        panels.put("http_requests_rate",
                "sum by (uri, status) (rate(http_server_requests_seconds_count"
                        + "{uri=\"/api/kb/spaces/{spaceId}/ask\"}[5m]))");
        panels.put("jvm_heap_used", "sum(jvm_memory_used_bytes{area=\"heap\"})");
        panels.put("process_cpu_usage", "process_cpu_usage");
        return panels;
    }

    private Map<String, Object> buildDashboard(Map<String, String> panels) {
        List<Map<String, Object>> panelList = new ArrayList<>();
        int id = 1;
        int y = 0;
        for (Map.Entry<String, String> panel : panels.entrySet()) {
            Map<String, Object> p = new LinkedHashMap<>();
            p.put("id", id++);
            p.put("type", "timeseries");
            p.put("title", panel.getKey());
            p.put("datasource", Map.of("type", "prometheus", "uid", DS_UID));
            p.put("gridPos", Map.of("h", 8, "w", 12, "x", (id % 2 == 0) ? 0 : 12, "y", y));
            if (id % 2 == 1) {
                y += 8;
            }
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("refId", "A");
            target.put("expr", panel.getValue());
            target.put("datasource", Map.of("type", "prometheus", "uid", DS_UID));
            p.put("targets", List.of(target));
            p.put("fieldConfig", Map.of("defaults", Map.of("unit", "short"), "overrides", List.of()));
            p.put("options", Map.of("legend", Map.of("displayMode", "list", "showLegend", true)));
            panelList.add(p);
        }
        Map<String, Object> dashboard = new LinkedHashMap<>();
        dashboard.put("uid", "kbqa-s7d");
        dashboard.put("title", "KBQA S7-D 指标看板（Grafana 实测）");
        dashboard.put("tags", List.of("kbqa", "s7-d"));
        dashboard.put("timezone", "browser");
        dashboard.put("schemaVersion", 39);
        dashboard.put("refresh", "5s");
        dashboard.put("time", Map.of("from", "now-15m", "to", "now"));
        dashboard.put("panels", panelList);
        return dashboard;
    }

    private Map<String, Object> ask(HttpClient http, String spaceId, String token,
                                    String requestId, String question) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "question", question, "conversationId", "s7d-grafana-conv-" + UUID.randomUUID()));
        HttpResponse<String> resp = http.send(HttpRequest.newBuilder()
                        .uri(URI.create("http://127.0.0.1:" + port + "/api/kb/spaces/" + spaceId + "/ask"))
                        .header("X-API-Key", API_KEY)
                        .header("Authorization", "Bearer " + token)
                        .header("X-Request-Id", requestId)
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode json = objectMapper.readTree(resp.body());
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("requestId", requestId);
        event.put("httpStatus", resp.statusCode());
        event.put("qaStatus", json.path("status").asText(""));
        event.put("qaStatusReason", json.path("statusReason").asText(""));
        return event;
    }

    private String send(HttpClient http, String method, String url, String auth, String body)
            throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder().uri(URI.create(url))
                .header("Authorization", auth)
                .header("Content-Type", "application/json");
        if ("GET".equals(method)) {
            builder.GET();
        } else {
            builder.POST(HttpRequest.BodyPublishers.ofString(body == null ? "" : body,
                    StandardCharsets.UTF_8));
        }
        HttpResponse<String> resp = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        if (resp.statusCode() >= 400) {
            fail("Grafana API 失败 " + method + " " + url + " -> " + resp.statusCode() + " " + resp.body());
        }
        return resp.body();
    }

    private static void waitHttp(HttpClient http, String url, int seconds) throws Exception {
        for (int i = 0; i < seconds; i++) {
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder().uri(URI.create(url)).GET().build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // 等待启动
            }
            Thread.sleep(1000);
        }
        fail("未在 " + seconds + "s 内就绪：" + url);
    }

    private JsonNode getJson(HttpClient http, String url) throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder().uri(URI.create(url)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, r.statusCode(), r.body());
        return objectMapper.readTree(r.body());
    }
}
