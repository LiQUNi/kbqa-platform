package com.kbqa.gateway;

import com.kbqa.config.ChatModelFactory;
import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.repository.ModelRouteConfigRepository;
import com.kbqa.gateway.support.GatewayTestSupport;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.github.resilience4j.ratelimiter.RateLimiterConfig;
import io.github.resilience4j.ratelimiter.RateLimiterRegistry;
import io.github.resilience4j.retry.RetryRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
 * S6-A 故障探针（<b>已按 S6-B 修复后的协议更新期望值</b>）。
 *
 * <p>修复前的实测记录保留在 docs/kbqa-optimization-v1/evidence/s6-a/probe-run.txt：
 * 401→4 次、400→2 次、同步超时 2009 ms、流式无空闲超时、Spring AI 默认重试 10 次。
 * 本类的断言现在是 D-07 协议值，作为回归门禁；行为细节测试见 {@link S6BResiliencePolicyTest}。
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
        RetryRegistry retryRegistry = RetryRegistry.of(GatewayRetryPolicy.retryConfig(properties));
        return new ResilienceSupport(circuitBreakerRegistry, rateLimiterRegistry, retryRegistry, properties);
    }

    private ModelGatewayImpl gateway(ChatClient client) {
        return new ModelGatewayImpl(client, mock(ChatModelFactory.class),
                new ModelRegistry("model-default", "model-pro", "model-fast", "model-vision"),
                routeService, properties, pricing, mock(UsageRecorder.class), resilienceSupport(),
                provider(null), provider(null), provider(null), false);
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
    void authErrorIsNotRetriedAndDoesNotFallback() {
        // S6-B 起：401 不可重试，也不切备用。修复前实测 4 次（2 候选 × 2 次），见 evidence/s6-a/probe-run.txt。
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("401 Unauthorized: invalid api key")));

        GatewayResponse response = gateway.call(kbRequest());

        assertEquals(ModelGatewayImpl.DEGRADED_ANSWER, response.content());
        assertEquals(1, calls.get(), "401 只允许 1 次尝试");
        note("401 upstream attempts=" + calls.get() + " (expected 1)");
    }

    @Test
    void badRequestIsNotRetried() {
        // S6-B 起：400 不重试（修复前实测 2 次）。
        properties.getRoutes().get("kb_qa").setFallbacks("");
        AtomicInteger calls = new AtomicInteger();
        ModelGatewayImpl gateway = gateway(failingAndCounting(calls,
                new NonTransientAiException("400 Bad Request: invalid parameter")));

        gateway.call(kbRequest());

        assertEquals(1, calls.get(), "400 只允许 1 次尝试");
        note("400 upstream attempts=" + calls.get() + " (expected 1)");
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
    void totalDeadlineStopsRetry() {
        // 修复前：超时包在重试内部，两次尝试各 1s，总耗时 2009ms（无共享 deadline）。
        // S6-B 起：总预算 1s 用尽即停，不得再开第二次尝试。
        properties.getRoutes().get("kb_qa").setFallbacks("");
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
                "总预算 1s 用尽后不得再重试，实测 " + elapsed + "ms");
        note("sync call elapsed=" + elapsed + "ms (total deadline=1s, retry stopped)");
    }

    @Test
    void streamIdleTimeoutIsEnforced() {
        // 修复前：Flux.never() 时网关不会自己超时（只能由下游 take 截断）。
        properties.getRoutes().get("kb_qa").setFallbacks("");
        properties.setStreamIdleTimeoutSeconds(1);
        ModelGatewayImpl gateway = gateway(GatewayTestSupport.streamingChatClient(Flux.never()));

        long start = System.currentTimeMillis();
        assertThrows(GatewayTimeoutException.class,
                () -> gateway.stream(kbRequest()).collectList().block());
        long elapsed = System.currentTimeMillis() - start;

        assertTrue(elapsed < 2500, "空闲超时应由网关触发，实测 " + elapsed + "ms");
        note("stream Flux.never() elapsed=" + elapsed + "ms (idle timeout fired)");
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
    void modelLayerHasNoHiddenRetry() {
        // 修复前：工厂构建的 ChatModel 复用 Spring AI 默认 RetryTemplate（10 次尝试）。
        // S6-B 起：显式使用网关提供的单次尝试模板，重试只发生在网关。
        RetryTemplate template = GatewayRetryPolicy.singleAttemptTemplate();
        assertEquals(1, maxAttemptsOf(template), "模型层模板必须只尝试 1 次");

        ChatModelFactory factory = new ChatModelFactory("http://127.0.0.1:1",
                OpenAiChatOptions.builder().model("probe-model").build(), 30);
        ChatModel model = factory.createChatModel("probe-key-not-real");

        assertSame(template, retryTemplateOf(model),
                "工厂构建的 ChatModel 必须使用单次尝试模板（无隐藏重试）");
        note("model retryTemplate maxAttempts=" + maxAttemptsOf(retryTemplateOf(model)));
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
        assertEquals(1, calls.get(), "callEntity 的 401 也只允许 1 次尝试");
        note("callEntity 401 upstream attempts=" + calls.get() + " (expected 1)");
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
