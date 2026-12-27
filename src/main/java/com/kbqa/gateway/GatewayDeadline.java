package com.kbqa.gateway;

import java.time.Duration;

/**
 * 一次请求的总预算（deadline）。
 *
 * <p>为什么需要它：单次尝试超时只能保证"一次调用不会卡太久"，但重试 × 候选模型会把它放大成
 * 4 × 30 s。deadline 是<b>整个请求</b>的硬上限，重试与降级都必须先看它还剩多少。
 */
public record GatewayDeadline(long expiresAtMillis) {

    public static GatewayDeadline fromNow(long seconds) {
        return new GatewayDeadline(System.currentTimeMillis() + Math.max(1, seconds) * 1000L);
    }

    public long remainingMillis() {
        return expiresAtMillis - System.currentTimeMillis();
    }

    public boolean expired() {
        return remainingMillis() <= 0;
    }

    /** 下一次尝试可用的超时：取"单次上限"与"剩余预算"的较小值。 */
    public Duration attemptTimeout(int perAttemptSeconds) {
        long perAttemptMillis = Math.max(1, perAttemptSeconds) * 1000L;
        return Duration.ofMillis(Math.min(perAttemptMillis, Math.max(1L, remainingMillis())));
    }
}
