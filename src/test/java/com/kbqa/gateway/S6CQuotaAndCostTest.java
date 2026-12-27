package com.kbqa.gateway;

import com.kbqa.config.ChatModelFactory;
import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.entity.LlmQuotaReservation;
import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.repository.LlmQuotaReservationRepository;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import com.kbqa.gateway.repository.ModelRouteConfigRepository;
import com.kbqa.gateway.support.GatewayTestSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.kbqa.gateway.support.GatewayTestSupport.provider;
import static com.kbqa.gateway.support.GatewayTestSupport.responseWithUsage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * S6-C：配额预占/结算/释放、用量幂等、未知成本标记与对账汇总。
 *
 * <p>数据库用测试配置的 H2 内存库；这能证明应用层状态机与算术正确，
 * 但<b>不替代</b> MySQL 上的并发/事务证据（残余风险见 evidence/s6-c/report.md）。
 */
@DataJpaTest
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class S6CQuotaAndCostTest {

    private static final String PRIMARY = "model-primary";
    private static final String FALLBACK = "model-fallback";

    @Autowired
    private LlmQuotaReservationRepository quotaRepository;

    @Autowired
    private LlmUsageRecordRepository usageRepository;

    private GatewayProperties properties;
    private QuotaService quotaService;
    private UsageRecorder usageRecorder;

    @BeforeEach
    void setUp() {
        quotaRepository.deleteAll();
        usageRepository.deleteAll();
        properties = new GatewayProperties();
        properties.setMeteringEnabled(true);
        properties.setMetricsEnabled(false);
        properties.setResilienceEnabled(false);
        properties.setRetryMaxAttempts(1);
        properties.getQuota().setUserDailyTokens(200L);
        properties.getQuota().setSpaceDailyTokens(1_000L);
        quotaService = new QuotaService(quotaRepository, properties);
        usageRecorder = new UsageRecorder(usageRepository, properties);
    }

    private ModelGatewayImpl gateway(org.springframework.ai.chat.client.ChatClient client) {
        GatewayProperties.Route route = new GatewayProperties.Route();
        route.setPrimary(PRIMARY);
        route.setFallbacks(FALLBACK);
        properties.getRoutes().put("kb_qa", route);
        GatewayProperties.Price price = new GatewayProperties.Price();
        price.setPromptPerMillion(1_000_000L);
        price.setCompletionPerMillion(2_000_000L);
        properties.getPricing().getModels().put(PRIMARY, price);
        properties.getPricing().getModels().put(FALLBACK, price);
        ModelRegistry registry = new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision");
        ModelRouteService routeService = new ModelRouteService(
                mock(ModelRouteConfigRepository.class), properties, registry);
        return new ModelGatewayImpl(client, mock(ChatModelFactory.class), registry, routeService, properties,
                new PricingCalculator(properties), usageRecorder, null,
                provider(null), provider(null), provider(quotaService), false);
    }

    private static GatewayRequest kbRequest(String question) {
        return GatewayRequest.builder(CallScene.KB_QA)
                .userPrompt(question).spaceId("space-1").userId("user-1").conversationId("conv-1").build();
    }

    // ------------------------------------------------------------------ 配额

    @Test
    void reservationIsCountedThenSettledWithActualTokens() {
        quotaService.reserve("user-1", "space-1", "trace-a", 100);
        assertEquals(100, quotaService.usedTokens("user-1", null, QuotaService.dayStart()));

        quotaService.settle("trace-a", 80);

        assertEquals(80, quotaService.usedTokens("user-1", null, QuotaService.dayStart()),
                "结算后按实际 token 计入，而不是一直占用预估值");
        LlmQuotaReservation stored = quotaRepository.findByTraceId("trace-a").orElseThrow();
        assertEquals(LlmQuotaReservation.STATUS_SETTLED, stored.getStatus());
        assertEquals(80, stored.getSettledTokens());
    }

    @Test
    void concurrentReservationsCannotExceedDailyLimit() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(10);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger accepted = new AtomicInteger();
        AtomicInteger rejected = new AtomicInteger();
        try {
            for (int i = 0; i < 10; i++) {
                String trace = "trace-concurrent-" + i;
                pool.submit(() -> {
                    start.await();
                    try {
                        quotaService.reserve("user-1", "space-1", trace, 50);
                        accepted.incrementAndGet();
                    } catch (QuotaExceededException e) {
                        rejected.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "并发预占应在 10s 内结束");
        } finally {
            pool.shutdownNow();
        }

        assertEquals(4, accepted.get(), "上限 200 / 每次 50，只允许 4 次预占成功");
        assertEquals(6, rejected.get());
        assertTrue(quotaService.usedTokens("user-1", null, QuotaService.dayStart()) <= 200,
                "已用 + 预占不得超过上限");
    }

    @Test
    void expiredReservationIsReleased() {
        Instant now = Instant.now();
        quotaRepository.save(new LlmQuotaReservation("trace-crash", "user-1", "space-1", 120,
                now.minusSeconds(300), now.minusSeconds(60)));
        assertEquals(0, quotaService.usedTokens("user-1", null, QuotaService.dayStart()),
                "过期预占不应继续占额度");

        int released = quotaService.releaseExpired();

        assertEquals(1, released);
        assertEquals(LlmQuotaReservation.STATUS_RELEASED,
                quotaRepository.findByTraceId("trace-crash").orElseThrow().getStatus());
    }

    @Test
    void quotaRejectionReturnsClearAnswerAndIsRecorded() {
        properties.getQuota().setUserDailyTokens(0L);
        AtomicInteger calls = new AtomicInteger();
        GatewayTestSupport.ClientWithSpec clientWithSpec = GatewayTestSupport.clientAndSpec();
        org.mockito.Mockito.when(clientWithSpec.spec().call()).thenAnswer(invocation -> {
            calls.incrementAndGet();
            return responseWithUsage("不该被调用", 1, 1);
        });
        ModelGatewayImpl gateway = gateway(clientWithSpec.client());

        GatewayResponse response = gateway.call(kbRequest("退票规则是什么"));

        assertEquals(ModelGatewayImpl.QUOTA_EXCEEDED_ANSWER, response.content());
        assertEquals(0, calls.get(), "配额超限时不得再打上游（否则配额形同虚设）");
        List<LlmUsageRecord> records = usageRepository.findAll();
        assertEquals(1, records.size());
        assertEquals("QUOTA_REJECTED", records.get(0).getOutcome());
        assertEquals("QUOTA_EXCEEDED", records.get(0).getErrorCode());
    }

    // ------------------------------------------------------------------ 用量幂等与未知成本

    @Test
    void usageRecordIsIdempotentByTraceAndAttempt() {
        usageRecorder.record(usageRecord("trace-idem", 0, "SUCCESS", 120L, false));
        usageRecorder.record(usageRecord("trace-idem", 0, "SUCCESS", 120L, false));
        assertEquals(1, usageRepository.count(), "同一 trace + attempt 重放只能留一条");

        usageRecorder.record(usageRecord("trace-idem", 1, "ERROR", 0L, false));
        assertEquals(2, usageRepository.count(), "真实第二次尝试（attempt=1）不能被幂等过滤掉");
    }

    @Test
    void unknownPriceIsFlaggedInsteadOfZero() {
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.chatClient(responseWithUsage("答案", 100, 20)));
        // 网关构造后再清空价格表：PricingCalculator 在调用时读取，模拟"上线了未定价的新模型"
        properties.getPricing().getModels().clear();

        gateway.call(kbRequest("退票规则是什么"));

        LlmUsageRecord record = usageRepository.findAll().get(0);
        assertEquals("CNY", record.getCurrency());
        assertTrue(Boolean.TRUE.equals(record.getCostUnknown()),
                "未配置单价必须标 unknown，不能写 0 冒充已知成本");
        assertEquals(0L, record.getCostMicros());
        assertFalse(new PricingCalculator(properties).estimate(PRIMARY, 100, 20).known());
    }

    // ------------------------------------------------------------------ 对账汇总

    @Test
    void reconciliationSeparatesRouteSourceAndUnknownCost() {
        List<LlmUsageRecord> records = new ArrayList<>();
        records.add(usageRecord("t1", 0, "SUCCESS", 300L, false, "PRIMARY", "ACTUAL"));
        records.add(usageRecord("t2", 0, "ERROR", 0L, false, "PRIMARY", "EMPTY"));
        records.add(usageRecord("t2", 1, "SUCCESS", 200L, false, "FALLBACK", "ACTUAL"));
        records.add(usageRecord("t3", 0, "SUCCESS", 0L, true, "PRIMARY", "ESTIMATED"));

        UsageReconciliationService.Summary summary = new UsageReconciliationService().summarize(records);

        assertEquals(4, summary.records());
        assertEquals(3, summary.successRecords());
        assertEquals(500L, summary.costMicrosKnown(), "已知成本不含 unknown 记录");
        assertEquals(1, summary.unknownCostRecords());
        assertEquals(2, summary.costMicrosByRoute().size());
        assertEquals(300L, summary.costMicrosByRoute().get("PRIMARY"));
        assertEquals(200L, summary.costMicrosByRoute().get("FALLBACK"));
        assertEquals(3, summary.countByOutcome().get("SUCCESS"));
        assertEquals(1, summary.countByOutcome().get("ERROR"));
        assertEquals("CNY", summary.currency());
    }

    private LlmUsageRecord usageRecord(String traceId, int attempt, String outcome, long costMicros, boolean unknown) {
        return usageRecord(traceId, attempt, outcome, costMicros, unknown, "PRIMARY", "ACTUAL");
    }

    private LlmUsageRecord usageRecord(String traceId, int attempt, String outcome, long costMicros,
                                       boolean unknown, String route, String source) {
        LlmUsageRecord record = new LlmUsageRecord();
        record.setTraceId(traceId);
        record.setAttemptNo(attempt);
        record.setUserId("user-1");
        record.setSpaceId("space-1");
        record.setScene("KB_QA");
        record.setModelId(PRIMARY);
        record.setRouteType(route);
        record.setPromptTokens(10);
        record.setCompletionTokens(5);
        record.setTotalTokens(15);
        record.setUsageSource(source);
        record.setCostMicros(costMicros);
        record.setCostUnknown(unknown);
        record.setCurrency("CNY");
        record.setLatencyMs(50);
        record.setCacheHit(false);
        record.setOutcome(outcome);
        record.setCreatedAt(Instant.now());
        return record;
    }

    @Test
    void degradedRunKeepsSuccessRateLatencyAndCostComparable() {
        // 固定输入 + stub：主模型 429 必然失败 → 备用模型成功。用于"降级后可用性/延迟/成本"可比，不代表真实模型质量。
        properties.setQuota(new GatewayProperties.Quota());
        properties.getQuota().setUserDailyTokens(1_000_000L);
        quotaService = new QuotaService(quotaRepository, properties);
        ModelGatewayImpl gateway = gateway(primaryFallbackClient(new AtomicInteger()));

        List<Long> latencies = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            long start = System.currentTimeMillis();
            GatewayResponse response = gateway.call(kbRequest("问题-" + i));
            latencies.add(System.currentTimeMillis() - start);
            assertEquals("备用答案", response.content());
            assertEquals(GatewayResponse.ROUTE_FALLBACK, response.routeType());
        }

        List<LlmUsageRecord> records = usageRepository.findAll();
        UsageReconciliationService.Summary summary = new UsageReconciliationService().summarize(records);
        assertEquals(10, summary.countByOutcome().getOrDefault("SUCCESS", 0));
        assertEquals(10, summary.countByOutcome().getOrDefault("ERROR", 0), "每次都有一次主模型失败记录");
        assertEquals(160L, summary.costMicrosByRoute().get("FALLBACK"),
                "备用 10 次 × (8 prompt + 4 completion × 2) 微元");
        assertEquals(0L, summary.costMicrosByRoute().get("PRIMARY"), "失败 attempt 没有 token 成本");
        assertTrue(summary.costMicrosKnown() > 0);
        assertEquals(0, summary.unknownCostRecords());
        Collections.sort(latencies);
        long p95 = latencies.get((int) Math.ceil(latencies.size() * 0.95) - 1);
        System.out.println("[S6C-REPORT] fallback success=" + summary.successRecords()
                + "/10, primary errors=" + summary.countByOutcome().get("ERROR")
                + ", p95=" + p95 + "ms, tokens=" + summary.totalTokens()
                + ", costMicrosKnown=" + summary.costMicrosKnown()
                + ", unknown=" + summary.unknownCostRecords());
    }

    /** 每次调用：第 1 次（主模型）抛 429，第 2 次（备用）返回固定答案；第 3/4 次同理循环。 */
    private static org.springframework.ai.chat.client.ChatClient primaryFallbackClient(AtomicInteger counter) {
        org.springframework.ai.chat.client.ChatClient client =
                mock(org.springframework.ai.chat.client.ChatClient.class);
        org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec spec =
                mock(org.springframework.ai.chat.client.ChatClient.ChatClientRequestSpec.class);
        org.mockito.Mockito.when(client.prompt()).thenReturn(spec);
        org.mockito.Mockito.when(spec.system(org.mockito.ArgumentMatchers.anyString())).thenReturn(spec);
        org.mockito.Mockito.when(spec.user(org.mockito.ArgumentMatchers.anyString())).thenReturn(spec);
        org.mockito.Mockito.when(spec.messages(org.mockito.ArgumentMatchers.anyList())).thenReturn(spec);
        org.mockito.Mockito.when(spec.options(org.mockito.ArgumentMatchers.any())).thenReturn(spec);
        org.springframework.ai.chat.client.ChatClient.CallResponseSpec callSpec =
                mock(org.springframework.ai.chat.client.ChatClient.CallResponseSpec.class);
        org.mockito.Mockito.when(spec.call()).thenReturn(callSpec);
        org.mockito.Mockito.when(callSpec.chatResponse()).thenAnswer(invocation -> {
            if (counter.incrementAndGet() % 2 == 1) {
                throw new org.springframework.ai.retry.TransientAiException("429 Too Many Requests");
            }
            return responseWithUsage("备用答案", 8, 4);
        });
        return client;
    }

    @Test
    void overLimitReservationIsRejected() {
        properties.getQuota().setUserDailyTokens(10L);
        assertThrows(QuotaExceededException.class,
                () -> quotaService.reserve("user-2", null, "trace-limit", 11));
        assertEquals(0, quotaService.usedTokens("user-2", null, QuotaService.dayStart()),
                "被拒绝的请求不得留下预占");
    }
}
