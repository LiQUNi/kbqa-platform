package com.kbqa.audit;

import com.kbqa.user.JwtAuthFilter;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * 安全审计服务（S5-C）。
 *
 * <p>字段固定为：actor / action / resourceType / resourceId / outcome / requestId / detail。
 * `detail` 在写入前经过 {@link LogSanitizer}，不会把令牌、密钥、邮箱或长数字串带进审计。
 * 审计失败不阻断业务（记录失败只打告警），但也不会被当作“没发生”。
 */
@Service
public class SecurityAuditService {

    public static final String OUTCOME_SUCCESS = "SUCCESS";
    public static final String OUTCOME_DENIED = "DENIED";
    public static final String OUTCOME_FAILED = "FAILED";

    private final SecurityAuditRepository repository;

    public SecurityAuditService(SecurityAuditRepository repository) {
        this.repository = repository;
    }

    public SecurityAuditLog record(String action, String resourceType, String resourceId,
                                   String outcome, String detail) {
        String actor = JwtAuthFilter.getCurrentUserId();
        String requestId = MDC.get("traceId");
        if (requestId == null || requestId.isBlank()) {
            requestId = UUID.randomUUID().toString();
        }
        SecurityAuditLog entry = new SecurityAuditLog(
                actor == null || actor.isBlank() ? "anonymous" : actor,
                action, resourceType, resourceId, outcome, requestId, LogSanitizer.redact(detail));
        try {
            return repository.save(entry);
        } catch (RuntimeException e) {
            // 审计写失败不能把业务一起拖垮，但必须留痕（不带 detail，避免二次泄露）
            org.slf4j.LoggerFactory.getLogger(SecurityAuditService.class)
                    .warn("审计写入失败：action={}, resource={}", action, resourceType);
            return entry;
        }
    }

    public List<SecurityAuditLog> forResource(String resourceType, String resourceId) {
        return repository.findByResourceTypeAndResourceIdOrderByOccurredAtDesc(resourceType, resourceId);
    }
}
