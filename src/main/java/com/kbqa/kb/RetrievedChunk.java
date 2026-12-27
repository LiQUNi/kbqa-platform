package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;

/**
 * 一条检索结果，连同它的分数来源。
 *
 * <p>“相似度”必须能追溯到它到底是什么分：{@code source=vector} 时 {@code vectorScore} 是向量库返回的原始分；
 * {@code source=bm25} 时只有 {@code bm25Score}；{@code source=database} 时只有 {@code lexicalScore}
 * （DB 词项重合）；{@code source=hybrid} 时带 {@code rrfRank}（融合名次）。
 * 缺失的一律为 {@code null}，不填 0，也不能把任一路的分数当作向量相似度或答案概率。
 */
public record RetrievedChunk(Chunk chunk, String source, Double vectorScore, Double lexicalScore,
                             Double bm25Score, Integer rrfRank, Double rerankScore) {

    public static final String SOURCE_VECTOR = "vector";
    public static final String SOURCE_DATABASE = "database";
    public static final String SOURCE_BM25 = "bm25";
    public static final String SOURCE_HYBRID = "hybrid";

    public RetrievedChunk(Chunk chunk, String source, Double vectorScore, Double lexicalScore) {
        this(chunk, source, vectorScore, lexicalScore, null, null, null);
    }

    public static RetrievedChunk fromVector(Chunk chunk, Double score) {
        return new RetrievedChunk(chunk, SOURCE_VECTOR, score, null, null, null, null);
    }

    public static RetrievedChunk fromDatabase(Chunk chunk, double lexicalScore) {
        return new RetrievedChunk(chunk, SOURCE_DATABASE, null, lexicalScore, null, null, null);
    }

    public static RetrievedChunk fromBm25(Chunk chunk, double bm25Score) {
        return new RetrievedChunk(chunk, SOURCE_BM25, null, null, bm25Score, null, null);
    }

    public static RetrievedChunk hybrid(Chunk chunk, Double vectorScore, Double bm25Score, int rrfRank) {
        return new RetrievedChunk(chunk, SOURCE_HYBRID, vectorScore, null, bm25Score, rrfRank, null);
    }

    public RetrievedChunk withRerank(Double score) {
        return new RetrievedChunk(chunk, source, vectorScore, lexicalScore, bm25Score, rrfRank, score);
    }

    /**
     * 单一“展示分”：按 重排分 → 向量分 → 词项分（bm25/DB）→ RRF 名次折算（1/rank）取第一个有值的。
     * 只用于排序展示与引用记录，不改变任何一路的原始含义。
     */
    public Double primaryScore() {
        if (rerankScore != null) return rerankScore;
        if (vectorScore != null) return vectorScore;
        if (bm25Score != null) return bm25Score;
        if (lexicalScore != null) return lexicalScore;
        if (rrfRank != null && rrfRank > 0) return 1d / rrfRank;
        return null;
    }

    /** 与展示分对应的来源标签（引用落库用）：hybrid+rerank / hybrid / vector / bm25 / database。 */
    public String scoreSource() {
        if (rerankScore != null) return SOURCE_HYBRID + "+rerank";
        return source;
    }
}
