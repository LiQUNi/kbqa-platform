package com.kbqa.gateway;

import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型调用错误分类（D-07 §2 的代码化）。
 *
 * <p>为什么"错误分类"要单独成类：原来的 {@code retryExceptions(Exception.class)} 会把 401/400
 * 也重试一遍——既浪费配额，也会把"Key 失效"这种确定性错误拖成 2 倍延迟。分类必须集中一处，
 * 否则重试策略、熔断、fallback 各自判断一次，迟早不一致。
 *
 * <p>判定顺序是"类型优先、消息次之、默认保守"：先看异常类型（Spring AI 已经按 4xx/5xx 分好），
 * 再看状态码/关键词，最后把无法识别的一律当作<b>不可重试</b>，避免未知错误引发重试风暴。
 */
public final class GatewayErrorClassifier {

    public enum Decision {
        /** 可以重试（同模型退避重试后仍失败，可再切备用模型）。 */
        RETRYABLE,
        /** 不可重试、也不切备用（换模型解决不了）。 */
        NON_RETRYABLE,
        /** 客户端取消，停止一切重试与降级。 */
        CANCELLED
    }

    private static final Pattern RETRYABLE_STATUS = Pattern.compile("\\b(408|429|500|502|503|504)\\b");
    private static final Pattern NON_RETRYABLE_STATUS = Pattern.compile("\\b(400|401|403|404|405|413|422)\\b");
    private static final Pattern CONTEXT_OVERFLOW = Pattern.compile(
            "(?i)(context[_\\- ]?length|maximum context|context window|too many tokens|token limit|exceeds the maximum)");
    private static final Pattern NETWORK = Pattern.compile(
            "(?i)(timed? ?out|timeout|connection reset|connection refused|broken pipe|remotely closed|"
                    + "temporarily unavailable|unexpected end of stream|handshake)");

    private GatewayErrorClassifier() {
    }

    public static Decision classify(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            Decision decision = classifySingle(current);
            if (decision != null) {
                return decision;
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return Decision.NON_RETRYABLE;
    }

    public static boolean isRetryable(Throwable error) {
        return classify(error) == Decision.RETRYABLE;
    }

    /**
     * 落库用的错误码：优先 HTTP 状态码，其次网关自己的超时/预算语义，最后是异常大类。
     * 用固定短码而不是整条异常信息，是为了让"失败率按原因分组"可统计。
     */
    public static String codeOf(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof GatewayDeadlineExceededException) {
                return "DEADLINE_EXCEEDED";
            }
            if (current instanceof GatewayTimeoutException) {
                return "TIMEOUT";
            }
            Integer status = statusOf(current);
            if (status != null) {
                return String.valueOf(status);
            }
            if (current instanceof CancellationException) {
                return "CANCELLED";
            }
            if (current instanceof TransientAiException) {
                return statusOrElse(current.getMessage(), "TRANSIENT");
            }
            if (current instanceof NonTransientAiException) {
                return statusOrElse(current.getMessage(), "NON_TRANSIENT");
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return "UNKNOWN";
    }

    /** 单层判定：返回 null 表示"这一层没有结论，继续看 cause"。 */
    private static Decision classifySingle(Throwable error) {
        if (error instanceof CancellationException || error instanceof InterruptedException) {
            return Decision.CANCELLED;
        }
        if (error instanceof GatewayDeadlineExceededException) {
            return Decision.NON_RETRYABLE;
        }
        if (error instanceof GatewayTimeoutException
                || error instanceof TransientAiException
                || error instanceof SocketTimeoutException
                || error instanceof ConnectException) {
            return Decision.RETRYABLE;
        }
        if (error instanceof NonTransientAiException) {
            return Decision.NON_RETRYABLE;
        }
        Integer status = statusOf(error);
        if (status != null) {
            return (status == 408 || status == 429 || status >= 500) ? Decision.RETRYABLE : Decision.NON_RETRYABLE;
        }
        String message = error.getMessage();
        if (message == null || message.isBlank()) {
            return null;
        }
        // 上下文超限经常同时带 400：必须排在状态码判断之前，避免被当成"普通 400"以外的东西
        if (CONTEXT_OVERFLOW.matcher(message).find()) {
            return Decision.NON_RETRYABLE;
        }
        if (RETRYABLE_STATUS.matcher(message).find()) {
            return Decision.RETRYABLE;
        }
        if (NON_RETRYABLE_STATUS.matcher(message).find()) {
            return Decision.NON_RETRYABLE;
        }
        if (NETWORK.matcher(message).find()) {
            return Decision.RETRYABLE;
        }
        return null;
    }

    private static Integer statusOf(Throwable error) {
        if (error instanceof HttpStatusCodeException httpError) {
            return httpError.getStatusCode().value();
        }
        if (error instanceof WebClientResponseException webError) {
            return webError.getStatusCode().value();
        }
        return null;
    }

    /** 类型已知但异常本身不带状态码时，尽量从消息里取出状态码，取不到才退回大类名。 */
    private static String statusOrElse(String message, String fallback) {
        Integer status = statusFromMessage(message);
        return status == null ? fallback : String.valueOf(status);
    }

    /** 诊断用：把消息里的状态码提取出来（仅在需要解释"为什么这样分类"时使用）。 */
    static Integer statusFromMessage(String message) {
        if (message == null) {
            return null;
        }
        Matcher matcher = Pattern.compile("\\b(\\d{3})\\b").matcher(message);
        return matcher.find() ? Integer.valueOf(matcher.group(1)) : null;
    }
}
