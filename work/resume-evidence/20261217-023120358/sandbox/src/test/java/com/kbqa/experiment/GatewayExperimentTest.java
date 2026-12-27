package com.kbqa.experiment;

import com.kbqa.config.ModelRegistry;
import com.kbqa.gateway.*;
import com.kbqa.gateway.repository.*;
import com.kbqa.kb.KbQaService;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.repository.KbMessageRepository;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import io.github.resilience4j.retry.*;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static com.kbqa.experiment.ProbeContext.*;
import static com.kbqa.gateway.support.GatewayTestSupport.responseWithUsage;
import static org.junit.jupiter.api.Assertions.*;

@SpringJUnitConfig(ProbeContext.class)
@TestPropertySource(properties = {"spring.datasource.url=jdbc:h2:mem:gateway_probe;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class GatewayExperimentTest {
    static final String QUESTION = "本地模型探针问题";
    static final String PRIMARY = "primary-local";
    static final String BACKUP = "backup-local";
    static final String DEGRADED = "当前模型服务繁忙，请稍后重试。";
    static final long DELAY_MS = 1800;

    @Autowired ModelRouteConfigRepository routes;
    @Autowired UsageRecorder recorder;
    @Autowired LlmUsageRecordRepository usage;
    @Autowired KnowledgeBaseService kb;
    @Autowired KbQaService qa;
    @Autowired KbMessageRepository messages;
    @Autowired PlatformTransactionManager transactions;
    @Autowired Index index;
    @Autowired Capture capture;

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final Map<String, String> scenarios = new ConcurrentHashMap<>();
    final Map<String, AtomicInteger> active = new ConcurrentHashMap<>();
    final AtomicReference<String> current = new AtomicReference<>();
    final Queue<Map<String, Object>> events = new ConcurrentLinkedQueue<>();
    final ExecutorService upstream = Executors.newVirtualThreadPerTaskExecutor();

    void event(String id, String model, String kind, Object detail) {
        events.add(row("id", id, "model", model, "event", kind, "detail", detail, "nano", System.nanoTime()));
    }

    @Test void runMatrixAndTrace() throws Exception {
        try (upstream) {
            try {
                for (String mode : List.of("A", "B", "C")) {
                    for (String scenario : List.of("normal", "primary-5xx", "primary-timeout", "both-5xx")) {
                        sync(rig(mode), "warm-" + mode + "-" + scenario, mode, "normal", false, PRIMARY);
                        Rig measured = rig(mode);
                        for (int n = 1; n <= 30; n++) {
                            String expected = switch (scenario) {
                                case "normal" -> PRIMARY;
                                case "both-5xx" -> null;
                                default -> mode.equals("A") ? null : BACKUP;
                            };
                            sync(measured, "sync-" + mode + "-" + scenario + "-" + n, mode, scenario, true, expected);
                        }
                    }
                }
                for (String scenario : List.of("before-first", "after-first", "cancel")) {
                    Rig rig = rig("C");
                    for (int n = 1; n <= 10; n++) stream(rig, scenario, n);
                }
                Rig accounting = rig("B");
                sync(accounting, "trace-missing", "B", "missing-usage", true, PRIMARY);
                sync(accounting, "trace-unknown", "B", "normal", true, "unknown-local");
                rollback(accounting);
                for (var record : usage.findAll()) log("usage", JSON.valueToTree(record));
                for (var meter : meters.getMeters()) {
                    log("meters", row("name", meter.getId().getName(), "tags", meter.getId().getTags().stream()
                            .collect(java.util.stream.Collectors.toMap(io.micrometer.core.instrument.Tag::getKey,
                                    io.micrometer.core.instrument.Tag::getValue)),
                            "measurements", java.util.stream.StreamSupport.stream(meter.measure().spliterator(), false)
                            .map(m -> row("stat", m.getStatistic().name(), "value", m.getValue())).toList()));
                }
            } finally {
                long deadline = System.nanoTime() + Duration.ofSeconds(4).toNanos();
                while (active.values().stream().anyMatch(value -> value.get() > 0) && System.nanoTime() < deadline) {
                    Thread.sleep(20);
                }

                for (var value : events) log("gateway-events", value);
            }
        }
    }

    @Test void diagnoseStream() throws Exception {
        Rig rig = rig("C");
        for (int n = 1; n <= 3; n++) stream(rig, "before-first", n);
        for (var value : events) log("gateway-events", value);
        for (var record : usage.findAll()) log("usage", JSON.valueToTree(record));
    }
    record Rig(ModelGatewayImpl gateway, ModelRouteService routes) {}

    Rig rig(String mode) {
        GatewayProperties props = new GatewayProperties();
        props.getCache().setEnabled(false);
        props.setResilienceEnabled("C".equals(mode));
        props.setTimeoutSeconds(1);
        props.setRetryMaxAttempts(2);
        props.setRateLimitPerModelPerSecond(100);
        var route = new GatewayProperties.Route();
        route.setPrimary(PRIMARY);
        if (!"A".equals(mode)) route.setFallbacks(BACKUP);
        props.getRoutes().put("kb_qa", route);
        for (String model : List.of(PRIMARY, BACKUP)) {
            var price = new GatewayProperties.Price();
            price.setPromptPerMillion(1_250_000);
            price.setCompletionPerMillion(2_750_000);
            props.getPricing().getModels().put(model, price);
        }

        var breaker = CircuitBreakerRegistry.of(CircuitBreakerConfig.custom().slidingWindowSize(10)
                .minimumNumberOfCalls(4).failureRateThreshold(50).waitDurationInOpenState(Duration.ofMinutes(2)).build());
        var limiter = RateLimiterRegistry.of(RateLimiterConfig.custom().limitForPeriod(100)
                .limitRefreshPeriod(Duration.ofSeconds(1)).timeoutDuration(Duration.ZERO).build());
        var retry = RetryRegistry.of(RetryConfig.custom().maxAttempts(2).waitDuration(Duration.ofMillis(5))
                .ignoreExceptions(CallNotPermittedException.class, RequestNotPermitted.class).build());
        for (String model : List.of(PRIMARY, BACKUP)) {
            breaker.circuitBreaker(model).getEventPublisher().onEvent(value ->
                    event(current.get(), model, "breaker-" + value.getEventType(),
                            value instanceof io.github.resilience4j.circuitbreaker.event.CircuitBreakerOnErrorEvent error
                                    ? error.getThrowable().getClass().getSimpleName() : null));
            limiter.rateLimiter(model).getEventPublisher().onFailure(value ->
                    event(current.get(), model, "rate-reject", null));
            retry.retry(model).getEventPublisher().onRetry(value -> event(current.get(), model, "retry",
                    value.getLastThrowable().getClass().getSimpleName()));
        }

        var support = new ResilienceSupport(breaker, limiter, retry, props);
        var registry = new ModelRegistry(PRIMARY, PRIMARY, BACKUP, PRIMARY);
        var routeService = new ModelRouteService(routes, props, registry);
        var providers = new StaticListableBeanFactory();
        providers.addBean("meter", meters);
        var gateway = new ModelGatewayImpl(ChatClient.create(new Stub()), null, registry, routeService, props,
                new PricingCalculator(props), recorder, support,
                providers.getBeanProvider(SemanticCache.class),
                providers.getBeanProvider(io.micrometer.core.instrument.MeterRegistry.class), false);
        return new Rig(gateway, routeService);
    }

    final class Stub implements ChatModel {
        @Override public ChatResponse call(Prompt prompt) {
            String id = current.get();
            String model = prompt.getOptions().getModel();
            String scenario = scenarios.get(id);
            Future<ChatResponse> response = upstream.submit(() -> {
                AtomicInteger inFlight = active.computeIfAbsent(id, key -> new AtomicInteger());
                inFlight.incrementAndGet();
                event(id, model, "stub-received", scenario);
                try {
                    if ("both-5xx".equals(scenario) || ("primary-5xx".equals(scenario) && PRIMARY.equals(model))) {
                        event(id, model, "stub-5xx", 503);
                        throw new IllegalStateException("synthetic upstream 503");
                    }
                    if ("primary-timeout".equals(scenario) && PRIMARY.equals(model)) Thread.sleep(DELAY_MS);
                    String content = "ok:" + model;
                    if ("missing-usage".equals(scenario)) return new ChatResponse(List.of(new Generation(
                            new org.springframework.ai.chat.messages.AssistantMessage(content))));
                    return responseWithUsage(content, 7, 3);
                } finally {
                    inFlight.decrementAndGet();
                    event(id, model, "stub-finished", null);
                }
            });
            try {
                return response.get(1300, TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                event(id, model, "transport-timeout", e.getClass().getSimpleName());
                throw new IllegalStateException("simulated transport timeout", e);
            } catch (InterruptedException e) {
                event(id, model, "adapter-interrupted", e.getClass().getSimpleName());
                Thread.currentThread().interrupt();
                throw new IllegalStateException("adapter interrupted", e);
            } catch (ExecutionException e) {
                throw new IllegalStateException(e.getCause().getMessage(), e.getCause());
            }
        }

        @Override public Flux<ChatResponse> stream(Prompt prompt) {
            String id = current.get();
            String model = prompt.getOptions().getModel();
            AtomicInteger tries = new AtomicInteger();
            return Flux.defer(() -> {
                int attempt = tries.incrementAndGet();
                String scenario = scenarios.get(id);
                event(id, model, "stream-subscribed", attempt);
                Flux<ChatResponse> stream = switch (scenario) {
                    case "before-first" -> attempt == 1
                            ? Flux.error(new IllegalStateException("synthetic-before-first"))
                            : Flux.just(responseWithUsage("full", 7, 3));
                    case "after-first" -> Flux.concat(Flux.just(responseWithUsage("part", 7, 1)),
                            Flux.error(new IllegalStateException("synthetic-after-first")));
                    default -> Flux.concat(Flux.just(responseWithUsage("part", 7, 1)), Flux.never());
                };
                return stream.doFinally(signal -> event(id, model, "stream-upstream-terminal", signal.name()));
            });
        }
    }

    GatewayRequest request(String id, String model) {
        return GatewayRequest.builder(CallScene.KB_QA).spaceId("gateway-space").userId("gateway-user")
                .userPrompt(QUESTION).conversationId(id).modelOverride(model).build();
    }

    void sync(Rig rig, String id, String mode, String scenario, boolean measured, String expected) throws Exception {
        current.set(id);
        scenarios.put(id, scenario);
        String override = "unknown-local".equals(expected) ? expected : null;
        long start = System.nanoTime();
        GatewayResponse response = null;
        String exception = null;
        try {
            response = rig.gateway().call(request(id, override));
        } catch (Exception e) {
            exception = e.toString();
        }
        double ms = VersionExperimentTest.millis(start);
        String content = response == null ? null : response.content();
        boolean valid = ("ok:" + PRIMARY).equals(content) || ("ok:" + BACKUP).equals(content)
                || (override != null && ("ok:" + override).equals(content));
        String target = expected == null ? DEGRADED : "ok:" + expected;
        var inFlight = active.get(id);
        log("gateway-sync", row("id", id, "mode", mode, "scenario", scenario, "measured", measured,
                "latencyMs", ms, "content", content, "valid", valid, "degraded", DEGRADED.equals(content),
                "matchesExpected", target.equals(content), "exception", exception, "expected", target,
                "model", response == null ? null : response.modelUsed(), "route", response == null ? null : response.routeType(),
                "activeAtReturn", inFlight == null ? 0 : inFlight.get(),
                "configuredCandidates", rig.routes().candidates("kb_qa", override)));
    }

    void stream(Rig rig, String scenario, int number) throws Exception {
        String id = "stream-" + scenario + "-" + number;
        current.set(id);
        scenarios.put(id, scenario);
        AtomicReference<String> signal = new AtomicReference<>();
        AtomicReference<Double> first = new AtomicReference<>();
        List<String> output = new ArrayList<>();
        long start = System.nanoTime();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Flux<String> received = rig.gateway().stream(request(id, null)).doFinally(s -> signal.set(s.name()));
        if ("cancel".equals(scenario)) received = received.take(1);
        received.doOnNext(piece -> {
            if (first.get() == null) first.set(VersionExperimentTest.millis(start));
            output.add(piece);
        }).doOnError(e -> { failure.set(e); if (Boolean.getBoolean("probe.stream.stack")) e.printStackTrace(); }).onErrorResume(e -> Flux.empty()).blockLast(Duration.ofSeconds(3));
        long deadline = System.nanoTime() + Duration.ofSeconds(2).toNanos();
        while (signal.get() == null && System.nanoTime() < deadline) Thread.sleep(5);
        log("gateway-stream", row("id", id, "scenario", scenario, "pieces", output, "firstMs", first.get(),
                "latencyMs", VersionExperimentTest.millis(start), "signal", signal.get(),
                "exception", failure.get() == null ? null : failure.get().toString(),
                "duplicateCount", output.size() - output.stream().distinct().count(),
                "valid", "ON_COMPLETE".equals(signal.get()) && output.equals(List.of("full"))));
    }

    void rollback(Rig rig) throws Exception {
        index.reset();
        var space = kb.createSpace("rollback-scope", "", "private", null);
        kb.uploadDocument(space.getId(), new MockMultipartFile("file", "rollback.txt",
                "text/plain", "本地模型探针问题 的合成检索证据".getBytes(StandardCharsets.UTF_8)));
        String id = "trace-rollback";
        current.set(id);
        scenarios.put(id, "normal");
        long before = usage.count();
        capture.forward = rig.gateway();
        AtomicInteger inside = new AtomicInteger();
        AtomicReference<String> content = new AtomicReference<>();
        try {
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                content.set(qa.ask(space.getId(), QUESTION, id, "gateway-user").answer());
                inside.set(messages.findByConversationIdOrderByCreatedAtAsc(id).size());
                status.setRollbackOnly();
            });
        } finally {
            capture.forward = null;
        }
        long delta = usage.count() - before;
        int after = messages.findByConversationIdOrderByCreatedAtAsc(id).size();
        boolean proxy = org.springframework.aop.support.AopUtils.isAopProxy(recorder);
        log("transaction", row("id", id, "outerMessagesBeforeRollback", inside.get(),
                "outerMessagesAfterRollback", after, "usageRowsAfterRollbackDelta", delta, "recorderSpringProxy", proxy,
                "answer", content.get()));
        assertTrue(proxy);
        assertEquals(2, inside.get());
        assertEquals(0, after);
        assertEquals(1, delta);
    }
}



