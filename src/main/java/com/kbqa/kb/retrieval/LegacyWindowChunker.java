package com.kbqa.kb.retrieval;

import java.util.ArrayList;
import java.util.List;

/**
 * 旧行为（S0/S1/S2 的固定窗口）：500 字窗口、100 字重叠，即步长 400。
 *
 * <p>默认保持该策略，保证 S1 冻结协议基线可复跑；结构切分是 S3 的可配置候选。
 * 区间按公式给出并与内容逐字一致；没有页信息，页码为 null。
 */
public final class LegacyWindowChunker implements ChunkingStrategy {

    public static final int CHUNK_SIZE = 500;
    public static final int CHUNK_OVERLAP = 100;

    @Override
    public String name() {
        return "legacy";
    }

    @Override
    public List<ChunkDraft> split(String text) {
        List<ChunkDraft> chunks = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return chunks;
        }
        if (text.length() <= CHUNK_SIZE) {
            chunks.add(new ChunkDraft(text, null, null, 0, text.length()));
            return chunks;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + CHUNK_SIZE, text.length());
            chunks.add(new ChunkDraft(text.substring(start, end), null, null, start, end));
            start += CHUNK_SIZE - CHUNK_OVERLAP;
        }
        return chunks;
    }
}
