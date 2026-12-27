package com.kbqa.kb.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S3-AC-01：结构切分可定位。
 *
 * <p>断言的是“实际产物与原文逐字对齐”，不是“切出来了”：
 * 标题路径保留、表格/列表不从中间断、每块内容等于原文对应区间、hash 可复算、页缺失为 null。
 */
class StructuralChunkerTest {

    private final StructuralChunker chunker = new StructuralChunker();

    @Test
    void headingsProduceFullHeadingPath() {
        String text = "# 政策总纲\n\n前言。\n\n## 1. 文档信息\n\n- 编号：A-1\n\n## 2. 收费规则\n\n超出 5 千克收费 60 元。\n";
        List<ChunkDraft> chunks = chunker.split(text);
        assertTrue(chunks.size() >= 3, "至少应有前言/文档信息/收费规则三块，实际 " + chunks.size());
        assertTrue(chunks.stream().anyMatch(c -> "政策总纲 > 1. 文档信息".equals(c.headingPath())));
        assertTrue(chunks.stream().anyMatch(c -> "政策总纲 > 2. 收费规则".equals(c.headingPath())));
        assertTrue(chunks.stream().allMatch(c -> text.substring(c.charStart(), c.charEnd()).equals(c.content())));
    }

    @Test
    void headingHierarchyIsTrackedAcrossLevels() {
        String text = "# 总纲\n\n## 一级\n\n### 二级\n\n关键条件：72 小时。\n";
        List<ChunkDraft> chunks = chunker.split(text);
        assertTrue(chunks.stream().anyMatch(c -> "总纲 > 一级 > 二级".equals(c.headingPath())
                && c.content().contains("72 小时")));
    }

    @Test
    void tableIsKeptWholeWithHeaderAndAllRows() {
        String text = "# 行李规范\n\n## 2. 免费行李额\n\n| 舱位 | 免费托运行李 | 手提行李 |\n"
                + "|---|---|---|\n| 经济舱 | 20 千克 | 5 千克 |\n| 公务舱 | 32 千克 | 10 千克 |\n\n补充说明。\n";
        List<ChunkDraft> chunks = chunker.split(text);
        ChunkDraft tableChunk = chunks.stream().filter(c -> c.content().contains("| 舱位 |")).findFirst().orElseThrow();
        assertTrue(tableChunk.content().contains("| 经济舱 | 20 千克 | 5 千克 |"), "表头与数据行必须在同一块");
        assertTrue(tableChunk.content().contains("| 公务舱 | 32 千克 | 10 千克 |"), "表格不得从中间断开");
        assertTrue(text.substring(tableChunk.charStart(), tableChunk.charEnd()).equals(tableChunk.content()));
    }

    @Test
    void longSectionSplitsAtBlankLinesWithoutBreakingLists() {
        StringBuilder text = new StringBuilder("# 长清单\n\n## 1. 逐项规则\n\n");
        for (int i = 0; i < 12; i++) {
            text.append("- 第 ").append(i + 1).append(" 条规则：")
                    .append("这是用于测试切分边界的合成说明文字。".repeat(3)).append('\n');
        }
        String content = text.toString();
        List<ChunkDraft> chunks = chunker.split(content);
        assertTrue(chunks.size() > 1, "超长小节必须拆分");
        for (ChunkDraft chunk : chunks) {
            assertEquals(content.substring(chunk.charStart(), chunk.charEnd()), chunk.content(),
                    "每块内容必须逐字等于原文区间");
            assertTrue(chunk.content().length() <= StructuralChunker.HARD_MAX_CHARS);
        }
        // 每个列表项要么完整出现在某块，要么完整出现在下一块：逐块检查“未闭合的行”
        for (int i = 1; i < chunks.size(); i++) {
            assertTrue(chunks.get(i - 1).content().endsWith("\n"),
                    "块尾不得停在列表项中间");
        }
    }

    @Test
    void trailingRemainderIsMergedIntoPreviousChunk() {
        String filler = "规则内容。".repeat(180);
        String text = "# 标题\n\n## 小节\n\n" + filler + "\n\n尾巴";
        List<ChunkDraft> chunks = chunker.split(text);
        assertEquals(2, chunks.size(), "标题小节 + 合并后的正文小节");
        ChunkDraft last = chunks.get(1);
        assertTrue(last.content().endsWith("尾巴"), "过短的尾块必须并入前一块");
        assertEquals(text.substring(last.charStart(), last.charEnd()), last.content());
    }

    @Test
    void pagesComeFromSpansAndAreNullWhenUnknown() {
        String text = "# 第一页\n\n第一页内容\n\n# 第二页\n\n第二页内容更多一些";
        int split = text.indexOf("# 第二页");
        List<PageSpan> pages = List.of(new PageSpan(1, 0, split), new PageSpan(2, split, text.length()));
        List<ChunkDraft> chunks = chunker.split(text, pages);
        assertTrue(chunks.stream().allMatch(c -> c.pageNumber() != null));
        assertTrue(chunks.stream().anyMatch(c -> c.pageNumber() == 1));
        assertTrue(chunks.stream().anyMatch(c -> c.pageNumber() == 2));

        List<ChunkDraft> withoutPages = chunker.split(text);
        assertTrue(withoutPages.stream().allMatch(c -> c.pageNumber() == null), "无页信息必须为 null，不编造");
    }

    @Test
    void contentHashIsStableAndMatchesContent() {
        String text = "# 标题\n\n## 小节\n\n退款时限 72 小时。\n";
        ChunkDraft first = chunker.split(text).get(0);
        ChunkDraft again = chunker.split(text).get(0);
        assertEquals(first.contentHash(), again.contentHash());
        assertEquals(64, first.contentHash().length());
        assertNotEquals(first.contentHash(), new ChunkDraft(first.content() + "x", null, null, 0, 0).contentHash());
    }

    @Test
    void legacyWindowMatchesOldFormula() {
        LegacyWindowChunker legacy = new LegacyWindowChunker();
        String text = "甲".repeat(1200);
        List<ChunkDraft> chunks = legacy.split(text);
        assertEquals(3, chunks.size());
        assertEquals(0, chunks.get(0).charStart());
        assertEquals(500, chunks.get(0).charEnd());
        assertEquals(400, chunks.get(1).charStart());
        assertEquals(900, chunks.get(1).charEnd());
        assertEquals(800, chunks.get(2).charStart());
        assertEquals(1200, chunks.get(2).charEnd());
        assertTrue(chunks.stream().allMatch(c -> c.pageNumber() == null && c.headingPath() == null));
        assertEquals("legacy", legacy.name());
    }
}
