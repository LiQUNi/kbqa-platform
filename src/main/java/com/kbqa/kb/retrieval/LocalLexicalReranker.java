package com.kbqa.kb.retrieval;

import com.kbqa.kb.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 本地确定性重排器 {@code local-lexical-v1}（D-04 冻结）。
 *
 * <p>这是“获准模型轨迹”的本地实现，不是训练型 Cross-Encoder：只用字段级词项覆盖、
 * 标题路径命中与分段长度惩罚打分，权重冻结在常量里，同输入必然同输出。语义型
 * Cross-Encoder 需要 D-07 预算，本阶段不启用。
 *
 * <p>有界：候选截断到 {@link #MAX_CANDIDATES}，输出截断到 {@link #MAX_OUTPUT}，
 * 超过 {@link #DEADLINE_MS} 毫秒、出现异常或非有限分数时回退原顺序并记录
 * {@code fallbackReason}；回退结果不带 {@code rerankScore}，不伪造分数。
 */
@Component
public class LocalLexicalReranker implements Reranker {

    public static final String MODEL_ID = "local-lexical-v1";
    public static final int MAX_CANDIDATES = 20;
    public static final int MAX_OUTPUT = 8;
    public static final long DEADLINE_MS = 200;

    /** 冻结权重：标题路径覆盖 0.25 + 正文覆盖 0.70 − 长度惩罚 0.05。 */
    static final double HEADING_WEIGHT = 0.25;
    static final double BODY_WEIGHT = 0.70;
    static final double LENGTH_WEIGHT = 0.05;
    static final int LENGTH_FULL_PENALTY_CHARS = 800;

    private final long deadlineMs;

    public LocalLexicalReranker() {
        this(DEADLINE_MS);
    }

    LocalLexicalReranker(long deadlineMs) {
        this.deadlineMs = deadlineMs;
    }

    @Override
    public String modelId() {
        return MODEL_ID;
    }

    @Override
    public Result rerank(String query, List<RetrievedChunk> candidates) {
        long started = System.nanoTime();
        List<RetrievedChunk> bounded = candidates == null ? List.of() : candidates.stream()
                .filter(candidate -> candidate != null && candidate.chunk() != null)
                .limit(MAX_CANDIDATES)
                .toList();
        if (bounded.isEmpty()) {
            return new Result(List.of(), MODEL_ID, elapsedMs(started), null, List.of());
        }
        try {
            List<Scored> scored = new ArrayList<>();
            for (RetrievedChunk candidate : bounded) {
                if (elapsedMs(started) > deadlineMs) {
                    return fallback(bounded, started, "deadline-" + deadlineMs + "ms");
                }
                double value = score(query, candidate);
                if (!Double.isFinite(value)) {
                    return fallback(bounded, started, "empty-result");
                }
                scored.add(new Scored(candidate, value));
            }
            scored.sort((a, b) -> {
                int byScore = Double.compare(b.score(), a.score());
                return byScore != 0 ? byScore : a.candidate().chunk().getId().compareTo(b.candidate().chunk().getId());
            });
            List<RetrievedChunk> ordered = scored.stream()
                    .limit(MAX_OUTPUT)
                    .map(scoredChunk -> scoredChunk.candidate().withRerank(scoredChunk.score()))
                    .toList();
            List<CandidateScore> scores = scored.stream()
                    .map(scoredChunk -> new CandidateScore(scoredChunk.candidate().chunk().getId(), scoredChunk.score()))
                    .toList();
            return new Result(ordered, MODEL_ID, elapsedMs(started), null, scores);
        } catch (RuntimeException e) {
            return fallback(bounded, started, "exception-" + e.getClass().getSimpleName());
        }
    }

    /** 单候选打分：只依赖 query 与 chunk 自身字段，确定性。 */
    protected double score(String query, RetrievedChunk candidate) {
        List<String> queryTerms = Bm25Scorer.tokenize(query).stream().distinct().toList();
        if (queryTerms.isEmpty()) {
            return 0;
        }
        String content = candidate.chunk().getContent() == null ? "" : candidate.chunk().getContent();
        Set<String> headingTerms = new HashSet<>(Bm25Scorer.tokenize(candidate.chunk().getHeading()));
        Set<String> bodyTerms = new HashSet<>(Bm25Scorer.tokenize(content));
        long headingHits = queryTerms.stream().filter(headingTerms::contains).count();
        long bodyHits = queryTerms.stream().filter(bodyTerms::contains).count();
        double headingCoverage = (double) headingHits / queryTerms.size();
        double bodyCoverage = (double) bodyHits / queryTerms.size();
        double lengthPenalty = Math.min(1d, content.length() / (double) LENGTH_FULL_PENALTY_CHARS);
        return HEADING_WEIGHT * headingCoverage + BODY_WEIGHT * bodyCoverage - LENGTH_WEIGHT * lengthPenalty;
    }

    private Result fallback(List<RetrievedChunk> bounded, long started, String reason) {
        return new Result(bounded.stream().limit(MAX_OUTPUT).toList(), MODEL_ID, elapsedMs(started), reason, List.of());
    }

    private long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    private record Scored(RetrievedChunk candidate, double score) {
    }
}
