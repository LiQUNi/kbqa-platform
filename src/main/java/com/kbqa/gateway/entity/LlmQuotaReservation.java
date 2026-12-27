package com.kbqa.gateway.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Token 配额预占记录。状态机：RESERVED → SETTLED（按实际用量结算）或 RELEASED（预占过期/请求失败未产生费用）。
 *
 * <p>为什么要"预占"而不是"用完再算"：并发下如果只统计已结算用量，10 个请求会同时认为"还没超配额"，
 * 一起打到上游；预占把"将要花的额度"提前占住，才有上限可言。
 */
@Entity
@Table(name = "llm_quota_reservation", indexes = {
        @Index(name = "idx_quota_user", columnList = "user_id,created_at"),
        @Index(name = "idx_quota_space", columnList = "space_id,created_at"),
        @Index(name = "idx_quota_status", columnList = "status,expires_at")
})
public class LlmQuotaReservation {

    public static final String STATUS_RESERVED = "RESERVED";
    public static final String STATUS_SETTLED = "SETTLED";
    public static final String STATUS_RELEASED = "RELEASED";

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(length = 36)
    private String id;

    /** 幂等键：一次请求（或一次流式请求）一个 traceId。 */
    @Column(name = "trace_id", length = 96, nullable = false, unique = true)
    private String traceId;

    @Column(name = "user_id", length = 64)
    private String userId;

    @Column(name = "space_id", length = 64)
    private String spaceId;

    @Column(name = "reserved_tokens", nullable = false)
    private int reservedTokens;

    @Column(name = "settled_tokens")
    private Integer settledTokens;

    @Column(name = "status", length = 16, nullable = false)
    private String status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    public LlmQuotaReservation() {
    }

    public LlmQuotaReservation(String traceId, String userId, String spaceId,
                               int reservedTokens, Instant createdAt, Instant expiresAt) {
        this.traceId = traceId;
        this.userId = userId;
        this.spaceId = spaceId;
        this.reservedTokens = reservedTokens;
        this.status = STATUS_RESERVED;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }

    public String getId() {
        return id;
    }

    public String getTraceId() {
        return traceId;
    }

    public String getUserId() {
        return userId;
    }

    public String getSpaceId() {
        return spaceId;
    }

    public int getReservedTokens() {
        return reservedTokens;
    }

    public Integer getSettledTokens() {
        return settledTokens;
    }

    public void setSettledTokens(Integer settledTokens) {
        this.settledTokens = settledTokens;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getSettledAt() {
        return settledAt;
    }

    public void setSettledAt(Instant settledAt) {
        this.settledAt = settledAt;
    }
}
