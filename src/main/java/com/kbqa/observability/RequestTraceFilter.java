package com.kbqa.observability;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;

/**
 * 每个 HTTP 请求绑定一个 requestId 到 MDC（日志/审计/用量可串联），并回写 X-Request-Id。
 *
 * <p>观测失败不能影响业务：requestId 读写失败时仍继续过滤链；结束时清理 MDC。
 * 访问日志只记录 method、路由模板、状态码与耗时，不含查询串、原始路径 ID、用户输入与答案。
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RequestTraceFilter extends OncePerRequestFilter {

    private static final Logger HTTP_LOG = LoggerFactory.getLogger("com.kbqa.observability.http");

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String requestId = TraceIds.sanitizeRequestId(request.getHeader(TraceIds.HEADER));
        if (requestId == null) {
            requestId = TraceIds.newRequestId();
        }
        String previous = MDC.get(TraceIds.MDC_TRACE_ID);
        boolean bound = false;
        long start = System.nanoTime();
        Throwable failure = null;
        try {
            try {
                MDC.put(TraceIds.MDC_TRACE_ID, requestId);
                bound = true;
                response.setHeader(TraceIds.HEADER, requestId);
            } catch (RuntimeException ignored) {
                // 追踪头/MDC 失败不阻断业务
            }
            chain.doFilter(request, response);
        } catch (Throwable t) {
            failure = t;
            throw t;
        } finally {
            try {
                String route = routePattern(request);
                long durationMs = (System.nanoTime() - start) / 1_000_000L;
                int status = failure != null ? 500 : response.getStatus();
                String errorClass = failure == null ? "none" : failure.getClass().getSimpleName();
                HTTP_LOG.info("{\"event\":\"http_request\",\"requestId\":\"" + json(requestId)
                        + "\",\"method\":\"" + json(request.getMethod())
                        + "\",\"route\":\"" + json(route)
                        + "\",\"status\":" + status
                        + ",\"durationMs\":" + durationMs
                        + ",\"errorClass\":\"" + json(errorClass) + "\"}");
            } catch (RuntimeException ignored) {
                // 日志失败不影响业务
            } finally {
                if (bound) {
                    MDC.remove(TraceIds.MDC_TRACE_ID);
                } else if (previous != null) {
                    MDC.put(TraceIds.MDC_TRACE_ID, previous);
                }
            }
        }
    }

    private static String routePattern(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null) {
            String value = pattern.toString();
            return value.length() <= 120 ? value : value.substring(0, 120);
        }
        return "unmatched";
    }

    private static String json(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(value.length() + 8);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format("\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
