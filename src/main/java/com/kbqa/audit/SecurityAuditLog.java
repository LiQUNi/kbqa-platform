package com.kbqa.audit;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * 安全审计（S5-C）：谁、在什么请求里、对哪个资源做了什么、结果如何。
 *
 * <p>只记录事实，不记录凭据/令牌/完整个人资料；detail 写入前必须经过 {@link LogSanitizer}。
 * 日志与审计都不是授权依据。
 */
@Entity
@Table(name = "security_audit_log", indexes = {
        @Index(name = "idx_audit_resource", columnList = "resource_type,resource_id"),
        @Index(name = "idx_audit_actor", columnList = "actor"),
        @Index(name = "idx_audit_at", columnList = "occurred_at")
})
public class SecurityAuditLog {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "actor", length = 80)
    private String actor;

    @Column(name = "action", nullable = false, length = 60)
    private String action;

    @Column(name = "resource_type", nullable = false, length = 40)
    private String resourceType;

    @Column(name = "resource_id", length = 120)
    private String resourceId;

    @Column(name = "outcome", nullable = false, length = 20)
    private String outcome;

    @Column(name = "request_id", length = 80)
    private String requestId;

    @Column(name = "detail", length = 500)
    private String detail;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        if (occurredAt == null) occurredAt = Instant.now();
    }

    public SecurityAuditLog() {
    }

    public SecurityAuditLog(String actor, String action, String resourceType, String resourceId,
                            String outcome, String requestId, String detail) {
        this.actor = actor;
        this.action = action;
        this.resourceType = resourceType;
        this.resourceId = resourceId;
        this.outcome = outcome;
        this.requestId = requestId;
        this.detail = detail;
    }

    public String getId() { return id; }
    public Instant getOccurredAt() { return occurredAt; }
    public String getActor() { return actor; }
    public String getAction() { return action; }
    public String getResourceType() { return resourceType; }
    public String getResourceId() { return resourceId; }
    public String getOutcome() { return outcome; }
    public String getRequestId() { return requestId; }
    public String getDetail() { return detail; }
}
