package com.kbqa.kb.retrieval;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** 切分/抽取共用的小工具：哈希、页归属。 */
final class ChunkingSupport {

    private ChunkingSupport() {
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    /** 区间命中的页：取与 [start, end) 重叠最多的页；无重叠返回 null（不编造页码）。 */
    static Integer pageOf(List<PageSpan> pages, int start, int end) {
        if (pages == null || pages.isEmpty()) return null;
        Integer bestPage = null;
        int bestOverlap = 0;
        for (PageSpan page : pages) {
            int overlap = Math.min(end, page.charEnd()) - Math.max(start, page.charStart());
            if (overlap > bestOverlap) {
                bestOverlap = overlap;
                bestPage = page.pageNumber();
            }
        }
        return bestPage;
    }
}
