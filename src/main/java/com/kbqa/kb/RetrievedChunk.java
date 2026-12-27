package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;

/**
 * 一条检索结果，连同它的分数来源。
 *
 * <p>“相似度”必须能追溯到它到底是什么分：{@code source=vector} 时 {@code vectorScore} 是向量库返回的原始分；
 * {@code source=database} 时只有 {@code lexicalScore}（DB 词项重合）。缺失的一律为 {@code null}，不填 0，
 * 也不能把词项重合度当作向量相似度或答案概率。
 */
public record RetrievedChunk(Chunk chunk, String source, Double vectorScore, Double lexicalScore) {

    public static final String SOURCE_VECTOR = "vector";
    public static final String SOURCE_DATABASE = "database";

    public static RetrievedChunk fromVector(Chunk chunk, Double score) {
        return new RetrievedChunk(chunk, SOURCE_VECTOR, score, null);
    }

    public static RetrievedChunk fromDatabase(Chunk chunk, double lexicalScore) {
        return new RetrievedChunk(chunk, SOURCE_DATABASE, null, lexicalScore);
    }
}
