package com.kbqa.observability;

import org.slf4j.MDC;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 请求关联与脱敏工具（S7-A）。
 *
 * <p>日志/指标只允许出现 requestId、脱敏后的 user/space/conversation 与有限枚举；
 * 不把原始用户输入、答案、凭据或原始用户/空间 ID 写进 trace。
 */
public final class TraceIds {

    public static final String HEADER = "X-Request-Id";
    public static final String MDC_TRACE_ID = "traceId";
    private static final Pattern SAFE_REQUEST_ID = Pattern.compile("^[A-Za-z0-9._:-]{1,64}$");

    private TraceIds() {
    }

    public static String newRequestId() {
        return "req-" + UUID.randomUUID();
    }

    /** 只接受有限字符集且长度受限的调用方 requestId；不合法返回 null（由调用方重新生成）。 */
    public static String sanitizeRequestId(String candidate) {
        if (candidate == null) {
            return null;
        }
        String trimmed = candidate.trim();
        return SAFE_REQUEST_ID.matcher(trimmed).matches() ? trimmed : null;
    }

    public static String currentRequestId() {
        String value = sanitizeRequestId(MDC.get(MDC_TRACE_ID));
        return value == null ? newRequestId() : value;
    }

    /** 稳定脱敏：同一 ID 在同进程内可关联，但不暴露原文；不可逆。 */
    public static String maskId(String raw) {
        if (raw == null || raw.isBlank()) {
            return "m-none";
        }
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(raw.getBytes(StandardCharsets.UTF_8));
            return "m-" + HexFormat.of().formatHex(hash).substring(0, 12);
        } catch (NoSuchAlgorithmException e) {
            // SHA-256 必然存在；万一也不退化成原文
            return "m-unavailable";
        }
    }
}
