package com.kbqa.gateway;

import com.kbqa.config.ChatModelFactory;
import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.repository.ModelRouteConfigRepository;
import com.kbqa.gateway.support.GatewayTestSupport;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.retry.RetryConfig;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.RetryUtils;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.retry.support.RetryTemplate;
import reactor.core.publisher.Flux;

import java.lang.reflect.Field;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static com.kbqa.gateway.support.GatewayTestSupport.provider;
import static com.kbqa.gateway.support.GatewayTestSupport.responseWithUsage;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S6-A 故障探针：记录<b>现状</b>的 retry / deadline / stream / 隐藏重试行为，作为
 * D-07 协议（stages/s6-model-governance/design/model-gateway-policy.md §9）差距表的实测依据。
 *
 * <p>这些断言描述的是“改造前确实如此”，不是“应当如此”。S6-B 修复后，本类的期望值必须同步改为
 * 协议要求（例如 401 从 4 次尝试变成 1 次），否则会出现“测试还在保护错误行为”。
 */
class S6AErrorPolicyProbeTest {

    private static final String PRIMARY = "model-primary";
    private static final String FALLBACK = "model-fallback";

    private GatewayProperties properties;
    private PricingCalculator pricing;
    private ModelRouteService routeService;

    @BeforeEach
    void setUp() {
        properties = new GatewayProperties();
        properties.setMetricsEnabled(false);
        properties.setResilienceEnabled(true);
        properties.setTimeoutSeconds(1);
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
        ModelRegistry modelRegistry = new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision");
        routeService = new ModelRouteService(mock(ModelRouteConfigRepository.class), properties, modelRegistry);
    }

    /** 与生产 ResilienceConfig 同参数（只把退避改成 0，避免测试等待）。 */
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
        RetryRegistry retryRegistry = RetryRegistry.of(RetryConfig.custom()
                .maxAttempts(properties.getRetryMaxAttempts())
                .waitDuration(Duration.ZERO)
                .retryExceptions(Exception.class)
                .build());
        return new ResilienceSupport(circuitBreakerRegistry, rateLimiterRegistry, retryRegistry, properties);
    }

    private ModelGatewayImpl gateway(ChatClient client) {
        return new ModelGatewayImpl(client, mock(ChatModelFactory.class),
                new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision"),
                routeService, properties, pricing, mock(UsageRecorder.class), resilienceSupport(),
                provider(null), provider(null), false);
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

    @Test
    void authErrorIsRetriedOnEveryCandidate() {
        // 现状：RetryConfig 以 Exception.class 为可重试条件，401 也重试；两个候选共 4 次尝试。
        // D-07 §2 要求：401/403 不重试、不切备用 → S6-B 修复后此处应为 1。
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("401 Unauthorized: invalid api key")));

        GatewayResponse response = gateway.call(kbRequest());

        assertEquals(ModelGatewayImpl.DEGRADED_ANSWER, response.content());
        assertEquals(4, calls.get(), "现状：401 在 2 个候选上各重试 2 次");
        note("401 upstream attempts=" + calls.get() + " (2 candidates x 2), expected 1");
    }

    @Test
    void badRequestIsRetried() {
        // 现状：400（参数/请求体非法）同样被重试 2 次；D-07 §2 要求 1 次。
        properties.getRoutes().get("kb_qa").setFallbacks("");
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("400 Bad Request: invalid parameter")));

        gateway.call(kbRequest());

        assertEquals(2, calls.get(), "现状：400 在单候选上重试 1 次（共 2 次尝试）");
        note("400 upstream attempts=" + calls.get() + " (single candidate), expected 1");
    }

    @Test
    void rateLimitIsRetried() {
        // 429 属于应当重试的分类（D-07 §2 与现状一致），作为对照基线。
        properties.getRoutes().get("kb_qa").setFallbacks("");
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new TransientAiException("429 Too Many Requests")));

        gateway.call(kbRequest());

        assertEquals(2, calls.get(), "429 应当重试：单候选 2 次尝试");
        note("429 upstream attempts=" + calls.get() + " (single candidate, matches policy)");
    }

    @Test
    void syncCallsHaveNoSharedDeadline() {
        // 现状：超时被包在重试内部，每次尝试各自 1s，没有共享 45s（探针里用 1s 模拟）总预算。
        // 期望的协议行为是“总 deadline 用尽即停止”，因此耗时应当接近单次超时，而不是 2 倍。
        properties.getRoutes().get("kb_qa").setFallbacks("");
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
        assertTrue(elapsed >= 1900,
                "现状：两次尝试各自超时，总耗时约 2×timeout，实测 " + elapsed + "ms");
        note("sync call elapsed=" + elapsed + "ms (timeout=1s, retry=2, no shared deadline)");
    }

    @Test
    void streamHasNoFirstByteTimeout() {
        // 现状：流式没有首字节超时/总时长上限，上游不产出任何片时请求一直挂着。
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(Flux.never()));

        long start = System.currentTimeMillis();
        List<String> texts = gateway.stream(kbRequest()).take(Duration.ofMillis(400)).collectList().block();
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(List.of(), texts);
        assertTrue(elapsed < 2000, "上游无产出时网关不会自己超时，只能由下游 take 截断，实测 " + elapsed + "ms");
        note("stream Flux.never() elapsed=" + elapsed + "ms (cut by take(400ms); no first-byte timeout in gateway)");
    }

    @Test
    void streamCancelPropagatesToUpstream() {
        // 现状已具备的能力：下游 take/dispose 会取消上游订阅（作为 S6-B 不得破坏的基线）。
        AtomicInteger cancelled = new AtomicInteger();
        Flux<ChatResponse> upstream = Flux.concat(
                        Flux.just(responseWithUsage("首片", 3, 1)),
                        Flux.<ChatResponse>never())
                .doOnCancel(cancelled::incrementAndGet);
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(upstream));

        List<String> texts = gateway.stream(kbRequest()).take(1).collectList().block();

        assertEquals(List.of("首片"), texts);
        assertEquals(1, cancelled.get(), "客户端截断后上游订阅应被取消，不能留后台悬挂");
        note("upstream cancel after client cut=" + cancelled.get() + " (baseline capability, must keep)");
    }

    @Test
    void springAiDefaultRetryTemplateAllowsTenAttempts() {
        // 现状：OpenAiChatModel 未指定 retryTemplate 时使用 Spring AI 默认模板（10 次尝试），
        // 它和网关自己的 retry 叠加，真实尝试数不可控。D-07 §2 要求显式替换为单次尝试模板。
        RetryTemplate template = RetryUtils.DEFAULT_RETRY_TEMPLATE;
        assertEquals(10, maxAttemptsOf(template),
                "Spring AI 默认 RetryTemplate 的尝试次数应为 10");

        ChatModelFactory factory = new ChatModelFactory("http://127.0.0.1:1",
                OpenAiChatOptions.builder().model("probe-model").build(), 30);
        ChatModel model = factory.createChatModel("probe-key-not-real");

        assertSame(template, retryTemplateOf(model),
                "现状：工厂构建的 ChatModel 直接复用了 Spring AI 默认 RetryTemplate（无自定义、不联网）");
        note("spring-ai default RetryTemplate maxAttempts=" + maxAttemptsOf(template)
                + ", ChatModelFactory ChatModel reuses same instance=" + (retryTemplateOf(model) == template));
    }

    @Test
    void entityAuthErrorIsRetried() {
        // 结构化调用走同一条韧性链路，因此 401 同样被重试（2 个候选 × 2 次）。
        AtomicInteger calls = new AtomicInteger();
        ChatClient client = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec spec = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.CallResponseSpec callSpec = mock(ChatClient.CallResponseSpec.class);
        when(client.prompt()).thenReturn(spec);
        when(spec.system(anyString())).thenReturn(spec);
        when(spec.user(anyString())).thenReturn(spec);
        when(spec.messages(anyList())).thenReturn(spec);
        when(spec.options(any())).thenReturn(spec);
        when(spec.call()).thenReturn(callSpec);
        when(callSpec.responseEntity(any(Class.class))).thenAnswer(invocation -> {
            calls.incrementAndGet();
            throw new NonTransientAiException("401 Unauthorized");
        });
        ModelGatewayImpl gateway = gateway(client);

        assertThrows(GatewayInvocationException.class,
                () -> gateway.callEntity(kbRequest(), String.class));
        assertEquals(4, calls.get(), "现状：callEntity 的 401 也在 2 个候选上各重试 2 次");
        note("callEntity 401 upstream attempts=" + calls.get() + " (2 candidates x 2), expected 1");
    }

    /** 探针输出：保留每一轮的真实观察值，作为 S6-A 证据的原始输入。 */
    private static void note(String message) {
        System.out.println("[S6A-PROBE] " + message);
    }

    private static int maxAttemptsOf(RetryTemplate template) {
        try {
            Field field = RetryTemplate.class.getDeclaredField("retryPolicy");
            field.setAccessible(true);
            Object policy = field.get(template);
            // 默认策略是 CompositeRetryPolicy（getMaxAttempts 为公开方法），
            // 换成 SimpleRetryPolicy 时同名方法依然可用。
            return (Integer) policy.getClass().getMethod("getMaxAttempts").invoke(policy);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("读取 RetryTemplate.retryPolicy 失败", e);
        }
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
}
