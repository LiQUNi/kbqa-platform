package com.kbqa.observability;

import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 问答 trace 落日志 + 分阶段指标。
 *
 * <p>只写脱敏字段与有限枚举标签，绝不把 userId/spaceId/question/answer 当指标标签。
 * 日志/指标任一步失败都吞掉，观测不能成为业务失败原因。
 */
@Component
public class QaTraceRecorder {

    private static final Logger TRACE_LOG = LoggerFactory.getLogger("com.kbqa.observability.qa");
    private final ObjectProvider<MeterRegistry> meters;

    @Autowired
    public QaTraceRecorder(ObjectProvider<MeterRegistry> meters) {
        this.meters = meters;
    }

    /** 单元测试/非容器装配用的无指标记录器（仍会写脱敏 trace 日志）。 */
    public static QaTraceRecorder noop() {
        return new QaTraceRecorder(null);
    }

    public void record(QaTrace trace) {
        if (trace == null) {
            return;
        }
        try {
            TRACE_LOG.info(toJson(trace));
        } catch (RuntimeException ignored) {
            // 日志失败不影响业务
        }
        try {
            MeterRegistry registry = meters == null ? null : meters.getIfAvailable();
            if (registry == null) {
                return;
            }
            String status = safe(trace.status(), "UNKNOWN");
            String reason = safe(trace.reason(), "NONE");
            registry.counter("kbqa_request_total", "status", status, "reason", reason).increment();

            StageTimings stages = trace.stages();
            if (stages != null) {
                timer(registry, "rewrite", stages.rewriteMs());
                timer(registry, "retrieval", stages.retrievalMs());
                timer(registry, "prompt", stages.promptMs());
                timer(registry, "llm", stages.llmMs());
                timer(registry, "trust", stages.trustMs());
                timer(registry, "citation", stages.citationMs());
                timer(registry, "total", stages.totalMs());
            }
            if (trace.citationTotal() > 0) {
                if (trace.citationValid() > 0) {
                    registry.counter("kbqa_citation_total", "validation", "valid")
                            .increment(trace.citationValid());
                }
                if (trace.citationInvalid() > 0) {
                    registry.counter("kbqa_citation_total", "validation", "invalid")
                            .increment(trace.citationInvalid());
                }
                if (trace.citationUnverified() > 0) {
                    registry.counter("kbqa_citation_total", "validation", "unverified")
                            .increment(trace.citationUnverified());
                }
            }
            if (trace.claimTotal() > 0) {
                if (trace.claimSupported() > 0) {
                    registry.counter("kbqa_claim_total", "support", "supported")
                            .increment(trace.claimSupported());
                }
                long unsupported = trace.claimTotal() - trace.claimSupported();
                if (unsupported > 0) {
                    registry.counter("kbqa_claim_total", "support", "other").increment(unsupported);
                }
            }
        } catch (RuntimeException ignored) {
            // 指标失败不影响业务
        }
    }

    private static void timer(MeterRegistry registry, String stage, long ms) {
        if (ms >= 0) {
            registry.timer("kbqa_request_duration", "stage", stage).record(Duration.ofMillis(ms));
        }
    }

    private static String safe(String value, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        // 只允许有限标签字符，防止外部值把标签打爆
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < value.length() && sb.length() < 48; i++) {
            char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            } else if (c >= 'a' && c <= 'z') {
                sb.append((char) (c - 32));
            }
        }
        return sb.length() == 0 ? fallback : sb.toString();
    }

    private static String toJson(QaTrace trace) {
        StageTimings s = trace.stages() == null ? new StageTimings(-1, -1, -1, -1, -1, -1, -1) : trace.stages();
        StringBuilder sb = new StringBuilder(1024);
        sb.append("{\"event\":\"qa_trace\"")
                .append(",\"requestId\":\"").append(json(trace.requestId()))
                .append("\",\"queryId\":\"").append(json(trace.queryId()))
                .append("\",\"messageId\":\"").append(json(trace.messageId()))
                .append("\",\"userMasked\":\"").append(json(trace.userMasked()))
                .append("\",\"spaceMasked\":\"").append(json(trace.spaceMasked()))
                .append("\",\"conversationMasked\":\"").append(json(trace.conversationMasked()))
                .append("\",\"status\":\"").append(json(trace.status()))
                .append("\",\"reason\":\"").append(json(trace.reason()))
                .append("\",\"rewrite\":{\"applied\":").append(trace.rewriteApplied())
                .append(",\"version\":\"").append(json(trace.rewriteVersion()))
                .append("\"},\"retrieval\":{\"mode\":\"").append(json(trace.retrievalMode()))
                .append("\",\"rerank\":\"").append(json(trace.rerankMode()))
                .append("\",\"chunking\":\"").append(json(trace.chunking()))
                .append("\",\"candidates\":[");
        List<Evidence> candidates = trace.evidence() == null ? List.of() : trace.evidence();
        for (int i = 0; i < candidates.size(); i++) {
            Evidence e = candidates.get(i);
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"chunkId\":\"").append(json(e.chunkId()))
                    .append("\",\"versionId\":\"").append(json(e.versionId()))
                    .append("\",\"documentId\":\"").append(json(e.documentId()))
                    .append("\",\"validation\":\"").append(json(e.validation()))
                    .append("\",\"failureCode\":\"").append(json(e.failureCode()))
                    .append("\"}");
        }
        sb.append("]},\"prompt\":{\"key\":\"").append(json(trace.promptKey()))
                .append("\",\"version\":").append(trace.promptVersion() == null ? "null" : trace.promptVersion())
                .append("},\"model\":{\"id\":\"").append(json(trace.model()))
                .append("\",\"routeType\":\"").append(json(trace.routeType()))
                .append("\",\"cacheHit\":").append(trace.cacheHit())
                .append(",\"usageSource\":\"").append(json(trace.usageSource()))
                .append("\",\"promptTokens\":").append(trace.promptTokens())
                .append(",\"completionTokens\":").append(trace.completionTokens())
                .append(",\"costMicros\":").append(trace.costMicros())
                .append("},\"stagesMs\":{\"rewrite\":").append(s.rewriteMs())
                .append(",\"retrieval\":").append(s.retrievalMs())
                .append(",\"prompt\":").append(s.promptMs())
                .append(",\"llm\":").append(s.llmMs())
                .append(",\"trust\":").append(s.trustMs())
                .append(",\"citation\":").append(s.citationMs())
                .append(",\"total\":").append(s.totalMs())
                .append("},\"citations\":{\"total\":").append(trace.citationTotal())
                .append(",\"valid\":").append(trace.citationValid())
                .append(",\"invalid\":").append(trace.citationInvalid())
                .append(",\"unverified\":").append(trace.citationUnverified())
                .append("},\"claims\":{\"total\":").append(trace.claimTotal())
                .append(",\"supported\":").append(trace.claimSupported())
                .append("}}");
        return sb.toString();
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

    public record Evidence(String chunkId, String versionId, String documentId,
                           String validation, String failureCode) {
    }

    public record StageTimings(long rewriteMs, long retrievalMs, long promptMs, long llmMs,
                               long trustMs, long citationMs, long totalMs) {
    }

    public record QaTrace(
            String requestId,
            String queryId,
            String messageId,
            String userMasked,
            String spaceMasked,
            String conversationMasked,
            String status,
            String reason,
            boolean rewriteApplied,
            String rewriteVersion,
            String retrievalMode,
            String rerankMode,
            String chunking,
            List<Evidence> evidence,
            String promptKey,
            Integer promptVersion,
            String model,
            String routeType,
            boolean cacheHit,
            String usageSource,
            int promptTokens,
            int completionTokens,
            long costMicros,
            StageTimings stages,
            int citationTotal,
            int citationValid,
            int citationInvalid,
            int citationUnverified,
            int claimTotal,
            int claimSupported
    ) {
    }
}
