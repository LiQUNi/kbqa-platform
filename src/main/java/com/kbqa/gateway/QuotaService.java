package com.kbqa.gateway;

import com.kbqa.gateway.entity.LlmQuotaReservation;
import com.kbqa.gateway.repository.LlmQuotaReservationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

/**
 * Token 配额：预占 → 结算 → 释放。
 *
 * <p>三条不变量：
 * <ol>
 *   <li>并发下"已用 + 预占 + 本次"不得超过上限——{@code reserve} 串行化（单实例），多实例需外部协调（残余风险已登记）。</li>
 *   <li>结算用真实 token，预占用估算 token；失败 attempt 也要结算（钱可能已经花了），但预占崩溃残留会被释放。</li>
 *   <li>所有判定都是 token 整数运算，单位与 {@link PricingCalculator} 的 token 口径一致。</li>
 * </ol>
 */
@Service
public class QuotaService {

    private static final Logger log = LoggerFactory.getLogger(QuotaService.class);

    private final LlmQuotaReservationRepository repository;
    private final GatewayProperties properties;

    public QuotaService(LlmQuotaReservationRepository repository, GatewayProperties properties) {
        this.repository = repository;
        this.properties = properties;
    }

    /**
     * 预占额度。返回的 {@link Reservation#tracked()} 为 false 表示配额功能关闭（不落库、不结算）。
     *
     * <p>方法级串行化保证"检查 + 落库"原子：不串行化时两个线程会同时看到"还有额度"。
     */
    @Transactional
    public synchronized Reservation reserve(String userId, String spaceId, String traceId, int estimatedTokens) {
        int tokens = Math.max(0, estimatedTokens);
        if (!properties.getQuota().isEnabled()) {
            return new Reservation(traceId, tokens, false);
        }
        releaseExpired();
        Instant dayStart = dayStart();
        long userUsed = usedTokens(userId, null, dayStart);
        long userLimit = properties.getQuota().getUserDailyTokens();
        if (userUsed + tokens > userLimit) {
            throw new QuotaExceededException("USER",
                    "用户 " + userId + " 今日 token 配额已用尽（已用 " + userUsed + " + 预占 " + tokens
                            + " > 上限 " + userLimit + "）");
        }
        if (spaceId != null) {
            long spaceUsed = usedTokens(null, spaceId, dayStart);
            long spaceLimit = properties.getQuota().getSpaceDailyTokens();
            if (spaceUsed + tokens > spaceLimit) {
                throw new QuotaExceededException("SPACE",
                        "知识空间 " + spaceId + " 今日 token 配额已用尽（已用 " + spaceUsed + " + 预占 " + tokens
                                + " > 上限 " + spaceLimit + "）");
            }
        }
        Instant now = Instant.now();
        Instant expiresAt = now.plusSeconds(Math.max(1, properties.getTotalDeadlineSeconds())
                + Math.max(0, properties.getQuota().getReservationGraceSeconds()));
        LlmQuotaReservation saved = repository.save(
                new LlmQuotaReservation(traceId, userId, spaceId, tokens, now, expiresAt));
        return new Reservation(saved.getTraceId(), tokens, true);
    }

    /** 按真实用量结算；找不到预占（配额关闭或已释放）时静默忽略。 */
    @Transactional
    public void settle(String traceId, int actualTokens) {
        if (traceId == null) {
            return;
        }
        repository.findByTraceId(traceId).ifPresent(reservation -> {
            if (!LlmQuotaReservation.STATUS_RESERVED.equals(reservation.getStatus())) {
                return;
            }
            reservation.setStatus(LlmQuotaReservation.STATUS_SETTLED);
            reservation.setSettledTokens(Math.max(0, actualTokens));
            reservation.setSettledAt(Instant.now());
            repository.save(reservation);
        });
    }

    /** 释放预占（请求失败且确定没有产生费用时使用）。 */
    @Transactional
    public void release(String traceId) {
        if (traceId == null) {
            return;
        }
        repository.findByTraceId(traceId).ifPresent(reservation -> {
            if (!LlmQuotaReservation.STATUS_RESERVED.equals(reservation.getStatus())) {
                return;
            }
            reservation.setStatus(LlmQuotaReservation.STATUS_RELEASED);
            reservation.setSettledTokens(0);
            repository.save(reservation);
        });
    }

    /** 崩溃恢复：超过"总 deadline + 余量"仍处于 RESERVED 的预占视为残留，释放掉。 */
    @Transactional
    public int releaseExpired() {
        List<LlmQuotaReservation> expired = repository.findByStatusAndExpiresAtBefore(
                LlmQuotaReservation.STATUS_RESERVED, Instant.now());
        for (LlmQuotaReservation reservation : expired) {
            reservation.setStatus(LlmQuotaReservation.STATUS_RELEASED);
            reservation.setSettledTokens(0);
            repository.save(reservation);
        }
        if (!expired.isEmpty()) {
            log.warn("已释放 {} 条过期配额预占（进程崩溃/请求中断残留）", expired.size());
        }
        return expired.size();
    }

    /** 当日已用：已结算按实际值、未过期预占按预占值、过期预占与已释放按 0。 */
    long usedTokens(String userId, String spaceId, Instant dayStart) {
        long total = 0L;
        Instant now = Instant.now();
        for (LlmQuotaReservation reservation : repository.findByCreatedAtGreaterThanEqual(dayStart)) {
            if (userId != null && !userId.equals(reservation.getUserId())) {
                continue;
            }
            if (spaceId != null && !spaceId.equals(reservation.getSpaceId())) {
                continue;
            }
            if (LlmQuotaReservation.STATUS_SETTLED.equals(reservation.getStatus())) {
                total += reservation.getSettledTokens() == null ? 0 : reservation.getSettledTokens();
            } else if (LlmQuotaReservation.STATUS_RESERVED.equals(reservation.getStatus())
                    && reservation.getExpiresAt().isAfter(now)) {
                total += reservation.getReservedTokens();
            }
        }
        return total;
    }

    static Instant dayStart() {
        return LocalDate.now(ZoneId.systemDefault()).atStartOfDay(ZoneId.systemDefault())
                .toInstant().truncatedTo(ChronoUnit.SECONDS);
    }

    public record Reservation(String traceId, int reservedTokens, boolean tracked) {
    }
}
