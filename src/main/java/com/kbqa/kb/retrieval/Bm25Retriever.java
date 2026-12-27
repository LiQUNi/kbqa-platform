package com.kbqa.kb.retrieval;

import com.kbqa.kb.ChunkEligibility;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 词项通道（BM25）：数据源是 DB 里经资格复核的 active chunk。
 *
 * <p>不持久化倒排表：每次按空间现算，避免新增一份需要失效/对账的派生存储；
 * 超过 {@link #MAX_CHUNKS} 个 active chunk 时关闭该通道并返回 {@link #STATUS_DISABLED_SCALE}，
 * 由调用方降级到 dense，而不是返回未排完的结果。
 */
@Component
public class Bm25Retriever {

    private static final Logger log = LoggerFactory.getLogger(Bm25Retriever.class);

    public static final int MAX_CHUNKS = 10_000;
    public static final String STATUS_OK = "ok";
    public static final String STATUS_DISABLED_SCALE = "bm25-disabled-scale";
    public static final String STATUS_UNAVAILABLE = "bm25-unavailable";

    private final ChunkRepository chunkRepo;
    private final ChunkEligibility eligibility;

    public Bm25Retriever(ChunkRepository chunkRepo, ChunkEligibility eligibility) {
        this.chunkRepo = chunkRepo;
        this.eligibility = eligibility;
    }

    public record Result(List<RetrievedChunk> chunks, String status) {
    }

    public Result search(String spaceId, String query, int topK) {
        if (spaceId == null || query == null || query.isBlank()) {
            return new Result(List.of(), STATUS_OK);
        }
        Map<String, Chunk> candidates = new HashMap<>();
        try {
            for (Chunk chunk : chunkRepo.findBySpaceIdAndEnabledTrue(spaceId)) {
                if (eligibility.isCurrent(chunk, spaceId, new HashMap<>())) {
                    candidates.put(chunk.getId(), chunk);
                }
            }
        } catch (RuntimeException e) {
            log.warn("BM25 通道读取 chunk 失败（{}），本请求降级到 dense", e.getClass().getSimpleName());
            return new Result(List.of(), STATUS_UNAVAILABLE);
        }
        if (candidates.isEmpty()) {
            return new Result(List.of(), STATUS_OK);
        }
        if (candidates.size() > MAX_CHUNKS) {
            log.warn("空间 {} 的 active chunk 数 {} 超过 BM25 上限 {}，本请求关闭词项通道",
                    spaceId, candidates.size(), MAX_CHUNKS);
            return new Result(List.of(), STATUS_DISABLED_SCALE);
        }
        List<Bm25Scorer.Doc> docs = candidates.values().stream()
                .map(chunk -> new Bm25Scorer.Doc(chunk.getId(), chunk.getContent()))
                .toList();
        List<RetrievedChunk> hits = Bm25Scorer.rank(query, docs).stream()
                .limit(Math.max(1, topK))
                .map(scored -> RetrievedChunk.fromBm25(candidates.get(scored.id()), scored.score()))
                .toList();
        return new Result(hits, STATUS_OK);
    }
}
