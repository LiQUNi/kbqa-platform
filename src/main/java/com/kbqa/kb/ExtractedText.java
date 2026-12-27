package com.kbqa.kb;

import com.kbqa.kb.retrieval.PageSpan;

import java.util.List;

/**
 * 抽取结果：原文 + 可选的页 → 字符区间映射。
 *
 * <p>纯文本没有页信息（{@code pages} 为空），chunk 页码必须为 null；
 * PDF 若由抽取器保留了页边界，则提供映射，切分时按区间落页，不靠猜测。
 */
public record ExtractedText(String text, List<PageSpan> pages) {

    public ExtractedText {
        text = text == null ? "" : text;
        pages = pages == null ? List.of() : List.copyOf(pages);
    }

    public static ExtractedText of(String text) {
        return new ExtractedText(text, List.of());
    }
}
