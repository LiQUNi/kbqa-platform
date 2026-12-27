package com.kbqa.kb.retrieval;

import java.util.List;

/**
 * 切分策略：把抽取后的原文切成带定位信息的 chunk。
 *
 * <p>策略是入库期（版本意图）的一部分：同一文档的不同版本可以用不同策略切，但同一版本必须
 * 记录自己实际使用的策略结果（chunk 区间/hash），否则评测与引用映射会漂移。
 */
public interface ChunkingStrategy {

    /** 写进配置与证据的策略名。 */
    String name();

    /** 纯文本切分（无页信息）。 */
    List<ChunkDraft> split(String text);

    /** 带页区间的切分；默认忽略页信息（页码为 null，不编造）。 */
    default List<ChunkDraft> split(String text, List<PageSpan> pages) {
        return split(text);
    }
}
