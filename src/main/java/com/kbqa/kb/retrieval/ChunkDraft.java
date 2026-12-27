package com.kbqa.kb.retrieval;

/**
 * 切分产物：一段原文切片 + 它的可定位信息。
 *
 * <p>{@code charStart}/{@code charEnd} 是抽取后原文的字符区间（左闭右开），
 * {@code content} 必须逐字等于该区间（否则评测/引用会落到错误位置）。
 * {@code pageNumber} 只在能确定页面归属时写入，缺失为 {@code null}，不编造。
 */
public record ChunkDraft(String content, String headingPath, Integer pageNumber,
                         int charStart, int charEnd) {

    public ChunkDraft {
        if (content == null) {
            throw new IllegalArgumentException("chunk 内容不能为空");
        }
        if (charStart < 0 || charEnd < charStart) {
            throw new IllegalArgumentException("chunk 区间非法: " + charStart + "-" + charEnd);
        }
    }

    public String contentHash() {
        return ChunkingSupport.sha256Hex(content);
    }
}
