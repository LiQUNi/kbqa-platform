package com.kbqa.kb.retrieval;

/**
 * 页 → 原文字符区间。只有抽取层真的知道页边界时才提供；纯文本没有页信息，
 * 列表为空表示“页码未知”，chunk 的 pageNumber 必须为 null 而不是 0 或猜测值。
 */
public record PageSpan(int pageNumber, int charStart, int charEnd) {

    public PageSpan {
        if (pageNumber < 1) throw new IllegalArgumentException("页码从 1 起: " + pageNumber);
        if (charStart < 0 || charEnd < charStart) {
            throw new IllegalArgumentException("页区间非法: " + charStart + "-" + charEnd);
        }
    }
}
