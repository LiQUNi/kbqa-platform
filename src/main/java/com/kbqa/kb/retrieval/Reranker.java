package com.kbqa.kb.retrieval;

import com.kbqa.kb.RetrievedChunk;

import java.util.List;

/**
 * 有界重排器契约（D-04 冻结：候选 ≤ 20、输出 ≤ 8、deadline 200ms）。
 *
 * <p>实现只能对传入候选重排/截断，不能引入候选之外的内容（不扩 scope）；
 * 超时、异常或空结果时由实现返回原顺序并写入 {@code fallbackReason}，调用方据此降级。
 * 每候选分与模型标识必须一并返回，便于把“效果变化是不是重排引起的”说清楚。
 */
public interface Reranker {

    record CandidateScore(String chunkId, double score) {
    }

    record Result(List<RetrievedChunk> chunks, String model, long elapsedMs,
                  String fallbackReason, List<CandidateScore> scores) {

        public boolean fallback() {
            return fallbackReason != null;
        }
    }

    String modelId();

    Result rerank(String query, List<RetrievedChunk> candidates);
}
