package com.kbqa.gateway;

import io.github.resilience4j.core.IntervalFunction;
import io.github.resilience4j.retry.RetryConfig;
import org.springframework.retry.support.RetryTemplate;

import java.time.Duration;

/**
 * 重试策略的唯一来源：生产配置与测试都用它，避免"测试里配一套、线上跑另一套"。
 *
 * <p>三条约束（D-07 §3）：
 * <ul>
 *   <li>只重试 {@link GatewayErrorClassifier} 判定为可重试的错误——401/400 不再重试；</li>
 *   <li>退避 200 ms 起、指数增长、带随机抖动，避免同刻重试叠加；</li>
 *   <li>尝试次数由 {@code retry-max-attempts} 控制，且总预算由 deadline 兜底。</li>
 * </ul>
 *
 * <p>另一个容易忽略的点：Spring AI 的 {@code OpenAiChatModel} 默认注入一个 <b>10 次尝试</b>的
 * RetryTemplate。网关自己已经负责重试，模型层再重试一次会让真实尝试数变成两者的乘积，
 * 所以模型构建时必须显式传入 {@link #singleAttemptTemplate()}。
 */
public final class GatewayRetryPolicy {

    private static final Duration INITIAL_BACKOFF = Duration.ofMillis(200);
    private static final double MULTIPLIER = 2.0;
    private static final double RANDOMIZATION_FACTOR = 0.5;

    /** 单次尝试模板：模型层不重试，重试只发生在网关（同一个请求只有一个重试预算）。 */
    private static final RetryTemplate SINGLE_ATTEMPT = RetryTemplate.builder().maxAttempts(1).build();

    private GatewayRetryPolicy() {
    }

    public static RetryConfig retryConfig(GatewayProperties properties) {
        return RetryConfig.custom()
                .maxAttempts(Math.max(1, properties.getRetryMaxAttempts()))
                .intervalFunction(IntervalFunction.ofExponentialRandomBackoff(
                        INITIAL_BACKOFF, MULTIPLIER, RANDOMIZATION_FACTOR))
                .retryOnException(GatewayErrorClassifier::isRetryable)
                .build();
    }

    public static RetryTemplate singleAttemptTemplate() {
        return SINGLE_ATTEMPT;
    }
}
