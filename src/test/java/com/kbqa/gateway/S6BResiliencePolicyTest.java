package com.kbqa.gateway;

import com.kbqa.config.ChatModelFactory;
import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.entity.PromptTemplate;
import com.kbqa.gateway.repository.ModelRouteConfigRepository;
import com.kbqa.gateway.repository.PromptTemplateRepository;
import com.kbqa.gateway.support.GatewayTestSupport;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.retry.support.RetryTemplate;
import reactor.core.publisher.Flux;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.kbqa.gateway.support.GatewayTestSupport.provider;
import static com.kbqa.gateway.support.GatewayTestSupport.responseWithUsage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S6-B 行为测试：错误分类、总 deadline、流式空闲/总时长、首片前备用、取消记账、
 * Prompt 发布校验与回滚、缓存敏感条件。
 *
 * <p>与 S6-A 探针的区别：探针记录"改造前确实如此"，这里断言"按 D-07 协议必须如此"。
 */
class S6BResiliencePolicyTest {

    private static final String PRIMARY = "model-primary";
    private static final String FALLBACK = "model-fallback";

    private GatewayProperties properties;
    private PricingCalculator pricing;
    private UsageRecorder usageRecorder;
    private ModelRouteService routeService;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.setMetricsEnabled(false);
        properties.setResilienceEnabled(true);
        properties.setTimeoutSeconds(1);
        properties.setTotalDeadlineSeconds(45);
        properties.setStreamIdleTimeoutSeconds(1);
        properties.setStreamTotalSeconds(90);
        properties.setRetryMaxAttempts(2);
        properties.setRateLimitPerModelPerSecond(1000);

        GatewayProperties.Route route = new GatewayProperties.Route();
        route.setPrimary(PRIMARY);
        route.setFallbacks(FALLBACK);
        properties.getRoutes().put("kb_qa", route);

        GatewayProperties.Price price = new GatewayProperties.Price();
        price.setPromptPerMillion(1_000_000L);
        price.setCompletionPerMillion(2_000_000L);
        properties.getPricing().getModels().put(PRIMARY, price);
        properties.getPricing().getModels().put(FALLBACK, price);

        pricing = new PricingCalculator(properties);
        usageRecorder = mock(UsageRecorder.class);
        ModelRegistry modelRegistry = new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision");
        routeService = new ModelRouteService(mock(ModelRouteConfigRepository.class), properties, modelRegistry);
    }

    private ResilienceSupport resilienceSupport() {
        CircuitBreakerRegistry circuitBreakerRegistry = CircuitBreakerRegistry.of(
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(10)
                        .minimumNumberOfCalls(5)
                        .failureRateThreshold(50f)
                        .waitDurationInOpenState(Duration.ofSeconds(30))
                        .permittedNumberOfCallsInHalfOpenState(2)
                        .build());
        RateLimiterRegistry rateLimiterRegistry = RateLimiterRegistry.of(
                RateLimiterConfig.custom()
                        .limitRefreshPeriod(Duration.ofSeconds(1))
                        .limitForPeriod(properties.getRateLimitPerModelPerSecond())
                        .timeoutDuration(Duration.ZERO)
                        .build());
        return new ResilienceSupport(circuitBreakerRegistry, rateLimiterRegistry,
                RetryRegistry.of(GatewayRetryPolicy.retryConfig(properties)), properties);
    }

    private ModelGatewayImpl gateway(ChatClient client) {
        return gateway(client, provider(null));
    }

    private ModelGatewayImpl gateway(ChatClient client,
                                     org.springframework.beans.factory.ObjectProvider<SemanticCache> cache) {
        return new ModelGatewayImpl(client, mock(ChatModelFactory.class),
                new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision"),
                routeService, properties, pricing, usageRecorder, resilienceSupport(),
                cache, provider(null), provider(null), false);
    }

    private static GatewayRequest kbRequest() {
        return GatewayRequest.builder(CallScene.KB_QA)
                .userPrompt("问题").spaceId("space-1").userId("user-1").conversationId("conv-1").build();
    }

    private static ChatClient failingAndCounting(AtomicInteger calls, RuntimeException error) {
        GatewayTestSupport.ClientWithSpec clientWithSpec = GatewayTestSupport.clientAndSpec();
        when(clientWithSpec.spec().call()).thenAnswer(invocation -> {
            calls.incrementAndGet();
            throw error;
        });
        return clientWithSpec.client();
    }

    private void noFallback() {
        properties.getRoutes().get("kb_qa").setFallbacks("");
    }

    // ------------------------------------------------------------------ 错误分类

    @Test
    void classifierFollowsFrozenPolicy() {
        assertEquals(GatewayErrorClassifier.Decision.RETRYABLE,
                GatewayErrorClassifier.classify(new TransientAiException("429 Too Many Requests")));
        assertEquals(GatewayErrorClassifier.Decision.RETRYABLE,
                GatewayErrorClassifier.classify(new RuntimeException("503 Service Unavailable")));
        assertEquals(GatewayErrorClassifier.Decision.RETRYABLE,
                GatewayErrorClassifier.classify(new GatewayTimeoutException("单次尝试超时")));
        assertEquals(GatewayErrorClassifier.Decision.RETRYABLE,
                GatewayErrorClassifier.classify(new RuntimeException("connection reset by peer")));

        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new NonTransientAiException("401 Unauthorized")));
        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new RuntimeException("400 Bad Request: invalid parameter")));
        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new RuntimeException("maximum context length exceeded")));
        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new GatewayDeadlineExceededException("预算用尽")));
        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new IllegalStateException("boom")),
                "未知异常必须保守处理为不可重试，避免重试风暴");

        assertEquals(GatewayErrorClassifier.Decision.CANCELLED,
                GatewayErrorClassifier.classify(new CancellationException("disposed")));
        assertEquals(GatewayErrorClassifier.Decision.NON_RETRYABLE,
                GatewayErrorClassifier.classify(new RuntimeException(new NonTransientAiException("403 Forbidden"))),
                "必须沿 cause 链判断，不能被外层包装异常掩盖");

        assertEquals("401", GatewayErrorClassifier.codeOf(new NonTransientAiException("401 Unauthorized")));
        assertEquals("TIMEOUT", GatewayErrorClassifier.codeOf(new GatewayTimeoutException("超时")));
        assertEquals("UNKNOWN", GatewayErrorClassifier.codeOf(new IllegalStateException("boom")));
    }

    @Test
    void authErrorIsNotRetriedAndDoesNotFallback() {
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("401 Unauthorized: invalid api key")));

        GatewayResponse response = gateway.call(kbRequest());

        assertEquals(ModelGatewayImpl.DEGRADED_ANSWER, response.content());
        assertEquals(1, calls.get(), "401 不可重试，也不应切备用模型");
    }

    @Test
    void badRequestIsNotRetried() {
        noFallback();
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("400 Bad Request: invalid parameter")));

        gateway.call(kbRequest());

        assertEquals(1, calls.get(), "400 不可重试");
    }

    @Test
    void rateLimitRetriesThenTriesFallback() {
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new TransientAiException("429 Too Many Requests")));

        gateway.call(kbRequest());

        assertEquals(4, calls.get(), "429 可重试：2 个候选 × 2 次尝试");
    }

    @Test
    void halfOpenStateLimitsProbeCalls() throws Exception {
        // 半开限量：打开后只允许 permittedNumberOfCallsInHalfOpenState 个探测，其余快速失败
        properties.setRetryMaxAttempts(1);
        CircuitBreakerRegistry registry = CircuitBreakerRegistry.of(
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(2)
                        .minimumNumberOfCalls(2)
                        .failureRateThreshold(50f)
                        .waitDurationInOpenState(Duration.ofMillis(300))
                        .permittedNumberOfCallsInHalfOpenState(2)
                        .build());
        RateLimiterRegistry rateLimiterRegistry = RateLimiterRegistry.of(
                RateLimiterConfig.custom()
                        .limitRefreshPeriod(Duration.ofSeconds(1))
                        .limitForPeriod(1000)
                        .timeoutDuration(Duration.ZERO)
                        .build());
        ResilienceSupport support = new ResilienceSupport(registry, rateLimiterRegistry,
                RetryRegistry.of(GatewayRetryPolicy.retryConfig(properties)), properties);

        for (int i = 0; i < 2; i++) {
            assertThrows(GatewayInvocationException.class, () -> support.execute("half-open-model", () -> {
                throw new RuntimeException("503 Service Unavailable");
            }));
        }
        assertEquals(io.github.resilience4j.circuitbreaker.CircuitBreaker.State.OPEN,
                support.stateOf("half-open-model"));

        Thread.sleep(350);

        AtomicInteger probes = new AtomicInteger();
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(5);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        try {
            for (int i = 0; i < 5; i++) {
                pool.submit(() -> {
                    start.await();
                    try {
                        support.execute("half-open-model", () -> {
                            probes.incrementAndGet();
                            throw new RuntimeException("503 Service Unavailable");
                        });
                    } catch (Exception ignored) {
                        // 探测失败会重新打开，这里只关心真正打到上游的次数
                    }
                    return null;
                });
            }
            start.countDown();
            pool.shutdown();
            assertTrue(pool.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS), "并发探测应在 5s 内结束");
        } finally {
            pool.shutdownNow();
        }

        assertTrue(probes.get() <= 2,
                "半开态只允许 2 个探测，实测打到上游 " + probes.get() + " 次");
        assertTrue(probes.get() >= 1, "半开态应当先允许探测，而不是永久拒绝");
    }

    // ------------------------------------------------------------------ 预算与流式

    @Test
    void deadlineCapsTotalRetryTime() {
        noFallback();
        properties.setTotalDeadlineSeconds(1);
        GatewayTestSupport.ClientWithSpec clientWithSpec = GatewayTestSupport.clientAndSpec();
        when(clientWithSpec.spec().call()).thenAnswer(invocation -> {
            Thread.sleep(1500);
            return null;
        });
        ModelGatewayImpl gateway = gateway(clientWithSpec.client());

        long start = System.currentTimeMillis();
        GatewayResponse response = gateway.call(kbRequest());
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(ModelGatewayImpl.DEGRADED_ANSWER, response.content());
        assertTrue(elapsed < 1900,
                "总预算 1s 用尽后不得再开第二次尝试，实测 " + elapsed + "ms");
    }

    @Test
    void streamIdleTimeoutFires() {
        noFallback();
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(Flux.never()));

        long start = System.currentTimeMillis();
        assertThrows(GatewayTimeoutException.class,
                () -> gateway.stream(kbRequest()).collectList().block());
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(elapsed < 2500, "空闲超时应当由网关触发，实测 " + elapsed + "ms");
    }

    @Test
    void streamFallsBackBeforeFirstByte() {
        properties.setResilienceEnabled(false);
        AtomicInteger subscriptions = new AtomicInteger();
        Flux<ChatResponse> upstream = Flux.defer(() -> subscriptions.incrementAndGet() == 1
                ? Flux.error(new TransientAiException("connection reset before first chunk"))
                : Flux.just(responseWithUsage("备用答案", 3, 1)));
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(upstream));

        List<String> texts = gateway.stream(kbRequest()).collectList().block();

        assertEquals(List.of("备用答案"), texts);
        assertEquals(2, subscriptions.get(), "首片前失败应当切到备用模型而不是直接失败");
    }

    @Test
    void streamDoesNotReplayAfterFirstByte() {
        properties.setResilienceEnabled(false);
        AtomicInteger subscriptions = new AtomicInteger();
        Flux<ChatResponse> upstream = Flux.defer(() -> {
            subscriptions.incrementAndGet();
            return Flux.concat(
                    Flux.just(responseWithUsage("半句", 3, 1)),
                    Flux.error(new TransientAiException("connection reset after output")));
        });
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(upstream));

        assertThrows(RuntimeException.class, () -> gateway.stream(kbRequest()).collectList().block());

        assertEquals(1, subscriptions.get(), "已经输出内容后不得重放/切备用，否则用户会看到两份答案");
    }

    @Test
    void streamCancelIsRecordedAsCancelled() {
        properties.setResilienceEnabled(false);
        Flux<ChatResponse> upstream = Flux.concat(
                Flux.just(responseWithUsage("首片", 3, 1)),
                Flux.<ChatResponse>never());
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(upstream));

        List<String> texts = gateway.stream(kbRequest()).take(1).collectList().block();
        assertEquals(List.of("首片"), texts);

        ArgumentCaptor<LlmUsageRecord> captor = ArgumentCaptor.forClass(LlmUsageRecord.class);
        verify(usageRecorder).record(captor.capture());
        assertEquals("CANCELLED", captor.getValue().getOutcome(),
                "客户端断开必须记 CANCELLED，而不是整块漏记或误记成功");
    }

    // ------------------------------------------------------------------ Prompt 与缓存

    @Test
    void promptPublishValidationRejectsBrokenTemplate() {
        PromptTemplate broken = new PromptTemplate(PromptTemplateService.KEY_KB_QA_PLAIN, 1,
                "缺少占位符的模板 {question}", false, null);
        PromptTemplateRepository repository = mock(PromptTemplateRepository.class);
        when(repository.findFirstByTemplateKeyOrderByVersionDesc(anyString())).thenReturn(Optional.empty());
        when(repository.findByTemplateKeyOrderByVersionDesc(anyString())).thenReturn(List.of(broken));
        when(repository.save(any(PromptTemplate.class))).thenAnswer(inv -> inv.getArgument(0));
        PromptTemplateService service = new PromptTemplateService(repository, properties);

        assertThrows(IllegalArgumentException.class, () -> service.createVersion(
                PromptTemplateService.KEY_KB_QA_PLAIN, "缺少占位符的模板 {question}", null),
                "缺少 {context} 的模板不允许发布");
        assertThrows(IllegalArgumentException.class, () -> service.activate(
                PromptTemplateService.KEY_KB_QA_PLAIN, 1),
                "历史坏版本也不允许被激活（否则回滚会把线上打挂）");
        assertThrows(IllegalArgumentException.class, () -> service.createVersion(
                PromptTemplateService.KEY_KB_QA_PLAIN, "x".repeat(20_001), null));
    }

    @Test
    void promptRollbackKeepsVersionHistoryAndContent() {
        PromptTemplate v1 = new PromptTemplate(PromptTemplateService.KEY_KB_QA_PLAIN, 1,
                "v1 {context} {question}", false, "first");
        PromptTemplate v2 = new PromptTemplate(PromptTemplateService.KEY_KB_QA_PLAIN, 2,
                "v2 {context} {question}", true, "second");
        PromptTemplateRepository repository = mock(PromptTemplateRepository.class);
        when(repository.findByTemplateKeyOrderByVersionDesc(PromptTemplateService.KEY_KB_QA_PLAIN))
                .thenReturn(List.of(v2, v1));
        PromptTemplateService service = new PromptTemplateService(repository, properties);

        PromptTemplate rolledBack = service.activate(PromptTemplateService.KEY_KB_QA_PLAIN, 1);

        assertEquals(1, rolledBack.getVersion());
        assertEquals("v1 {context} {question}", rolledBack.getContent(), "回滚切指针，不改写历史版本内容");
        assertTrue(v1.isActive());
        assertFalse(v2.isActive());
        assertEquals(2, v2.getVersion(), "旧版本保留在历史里，可再次激活");
    }

    @Test
    void sensitiveQuestionsBypassSemanticCache() {
        SemanticCache cache = mock(SemanticCache.class);
        when(cache.lookup(anyString(), anyString(), anyString(), any(), any(), any()))
                .thenReturn(Optional.empty());
        ChatClient client = GatewayTestSupport.chatClient(responseWithUsage("正常答案", 3, 1));
        ModelGatewayImpl gateway = gateway(client, provider(cache));

        gateway.call(GatewayRequest.builder(CallScene.KB_QA)
                .userPrompt("退款 199 元怎么算").spaceId("space-1").userId("user-1").build());

        verify(cache, never()).lookup(any(), any(), any(), any(), any(), any());
        verify(cache, never()).store(any(), any(), any(), any(), any(), any(), any());

        gateway.call(GatewayRequest.builder(CallScene.KB_QA)
                .userPrompt("退票规则是什么").spaceId("space-1").userId("user-1").build());

        verify(cache).lookup(eq("space-1"), eq("退票规则是什么"), eq(PRIMARY), any(), any(), any());
    }

    @Test
    void modelsAreBuiltWithSingleAttemptRetryTemplate() {
        ChatModelFactory factory = new ChatModelFactory("http://127.0.0.1:1",
                OpenAiChatOptions.builder().model("probe-model").build(), 30);
        ChatModel model = factory.createChatModel("probe-key-not-real");

        RetryTemplate template = retryTemplateOf(model);
        assertSame(GatewayRetryPolicy.singleAttemptTemplate(), template,
                "模型层必须使用网关提供的单次尝试模板，禁止隐藏重试");
        assertEquals(1, maxAttemptsOf(template));
    }

    private static RetryTemplate retryTemplateOf(ChatModel model) {
        try {
            Field field = model.getClass().getDeclaredField("retryTemplate");
            field.setAccessible(true);
            return (RetryTemplate) field.get(model);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 ChatModel.retryTemplate 失败", e);
        }
    }

    private static int maxAttemptsOf(RetryTemplate template) {
        try {
            Field field = RetryTemplate.class.getDeclaredField("retryPolicy");
            field.setAccessible(true);
            Object policy = field.get(template);
            return (Integer) policy.getClass().getMethod("getMaxAttempts").invoke(policy);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 RetryTemplate.retryPolicy 失败", e);
        }
    }
}
