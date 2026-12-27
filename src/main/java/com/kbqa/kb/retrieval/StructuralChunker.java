package com.kbqa.kb.retrieval;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 结构切分：按 Markdown 小节切，保留标题路径、原文区间、内容 hash 与可确定时的页码。
 *
 * <p>规则（与 D-04 冻结一致）：
 * <ul>
 *   <li>标题行（{@code ^#{1,6}\s}）是小节边界；小节 = 标题行 + 其后正文；</li>
 *   <li>小节超过 {@link #MAX_CHARS} 时按空行 → 行边界拆分，块间不重叠；</li>
 *   <li>表格与列表块不从中间拆开（上限 {@link #HARD_MAX_CHARS}，受 DB content 4000 约束）；</li>
 *   <li>每块内容逐字等于原文区间 {@code [charStart, charEnd)}，保证引用/评测可解析；</li>
 *   <li>页信息缺失时为 null，不编造。</li>
 * </ul>
 */
public final class StructuralChunker implements ChunkingStrategy {

    public static final int MAX_CHARS = 800;
    public static final int HARD_MAX_CHARS = 3600;
    static final int MIN_BREAK_CHARS = 200;
    static final int MIN_TRAILING_CHARS = 120;

    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+.*$");
    private static final String PATH_SEPARATOR = " > ";

    @Override
    public String name() {
        return "structural";
    }

    @Override
    public List<ChunkDraft> split(String text) {
        return split(text, List.of());
    }

    @Override
    public List<ChunkDraft> split(String text, List<PageSpan> pages) {
        List<ChunkDraft> drafts = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return drafts;
        }
        for (Section section : sections(text)) {
            emitSection(text, section, pages, drafts);
        }
        return drafts;
    }

    // ------------------------------------------------------------------ 小节

    private record Section(int start, int end, String headingPath) {
    }

    private record Line(int start, int end) {
    }

    private List<Section> sections(String text) {
        List<Line> lines = lines(text);
        List<Section> sections = new ArrayList<>();
        Deque<String> stack = new ArrayDeque<>();
        int sectionStart = 0;
        String currentPath = null;
        for (Line line : lines) {
            String content = text.substring(line.start(), line.end());
            if (!HEADING.matcher(content).matches()) {
                continue;
            }
            if (line.start() > sectionStart) {
                sections.add(new Section(sectionStart, line.start(), currentPath));
            }
            int level = headingLevel(content);
            while (stack.size() >= level) {
                stack.removeLast();
            }
            stack.addLast(content.substring(level).trim());
            currentPath = String.join(PATH_SEPARATOR, stack);
            sectionStart = line.start();
        }
        if (sectionStart < text.length()) {
            sections.add(new Section(sectionStart, text.length(), currentPath));
        }
        return sections;
    }

    private static int headingLevel(String line) {
        int level = 0;
        while (level < line.length() && line.charAt(level) == '#') {
            level++;
        }
        return level;
    }

    private static List<Line> lines(String text) {
        List<Line> lines = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lines.add(new Line(start, i));
                start = i + 1;
            }
        }
        if (start <= text.length() - 1) {
            lines.add(new Line(start, text.length()));
        }
        return lines;
    }

    // ------------------------------------------------------------------ 小节内切分

    private void emitSection(String text, Section section, List<PageSpan> pages, List<ChunkDraft> drafts) {
        int start = section.start();
        while (start < section.end()) {
            int remaining = section.end() - start;
            if (remaining <= MAX_CHARS) {
                // 只在同一小节内合并尾块；跨小节合并会把标题路径和小节边界弄丢
                if (remaining < MIN_TRAILING_CHARS && !drafts.isEmpty()
                        && drafts.get(drafts.size() - 1).charEnd() == start
                        && drafts.get(drafts.size() - 1).charStart() >= section.start()) {
                    mergeIntoPrevious(text, section, pages, drafts);
                } else {
                    add(text, section, pages, drafts, start, section.end());
                }
                return;
            }
            int cut = chooseCut(text, start, section.end());
            add(text, section, pages, drafts, start, cut);
            start = cut;
        }
    }

    private int chooseCut(String text, int start, int sectionEnd) {
        int limit = start + MAX_CHARS;
        int cut = -1;
        int blank = text.lastIndexOf("\n\n", limit - 1);
        if (blank > start + MIN_BREAK_CHARS) {
            cut = blank + 2;
        } else {
            int newline = text.lastIndexOf('\n', limit - 1);
            if (newline > start + MIN_BREAK_CHARS) {
                cut = newline + 1;
            }
        }
        if (cut <= start) {
            cut = Math.min(limit, sectionEnd);
        }
        return keepProtectedBlockWhole(text, start, cut, sectionEnd);
    }

    /**
     * 表格/列表/引用块不从中间切断：优先延伸到块尾；块本身超过硬上限时退到块首（或硬上限）。
     */
    private int keepProtectedBlockWhole(String text, int start, int cut, int sectionEnd) {
        int blockEnd = protectedBlockEnd(text, cut, sectionEnd);
        if (blockEnd <= cut) {
            return Math.min(cut, sectionEnd);
        }
        if (blockEnd - start <= HARD_MAX_CHARS) {
            return blockEnd;
        }
        int blockStart = protectedBlockStart(text, cut);
        if (blockStart > start) {
            return blockStart;
        }
        return Math.min(start + HARD_MAX_CHARS, sectionEnd);
    }

    /** cut 所在位置是否落在受保护块内；是则返回该块结束偏移，否则返回 cut。 */
    private int protectedBlockEnd(String text, int cut, int sectionEnd) {
        if (cut >= sectionEnd || cut <= 0) return cut;
        int lineStart = text.lastIndexOf('\n', cut - 1) + 1;
        String line = lineAt(text, lineStart);
        String kind = protectedKind(line.trim());
        if (kind == null) return cut;
        int position = lineStart;
        int end = cut;
        while (position < sectionEnd) {
            String current = lineAt(text, position).trim();
            if (!kind.equals(protectedKind(current))) {
                break;
            }
            end = nextLineStart(text, position);
            if (end >= sectionEnd) return sectionEnd;
            position = end;
        }
        return end;
    }

    private int protectedBlockStart(String text, int position) {
        int lineStart = text.lastIndexOf('\n', position - 1) + 1;
        String kind = protectedKind(lineAt(text, lineStart).trim());
        while (lineStart > 0) {
            int previousStart = text.lastIndexOf('\n', lineStart - 2) + 1;
            if (!kind.equals(protectedKind(lineAt(text, previousStart).trim()))) {
                break;
            }
            lineStart = previousStart;
        }
        return lineStart;
    }

    private static String lineAt(String text, int lineStart) {
        int end = text.indexOf('\n', lineStart);
        return end < 0 ? text.substring(lineStart) : text.substring(lineStart, end);
    }

    private static int nextLineStart(String text, int lineStart) {
        int end = text.indexOf('\n', lineStart);
        return end < 0 ? text.length() : end + 1;
    }

    private static String protectedKind(String trimmedLine) {
        if (trimmedLine.startsWith("|")) return "table";
        if (trimmedLine.startsWith("- ") || trimmedLine.startsWith("* ")
                || trimmedLine.startsWith("+ ") || LIST_ITEM.matcher(trimmedLine).matches()) {
            return "list";
        }
        if (trimmedLine.startsWith(">")) return "quote";
        return null;
    }

    private static final Pattern LIST_ITEM = Pattern.compile("^\\d+[.)]\\s+.*$");

    private void add(String text, Section section, List<PageSpan> pages,
                     List<ChunkDraft> drafts, int start, int end) {
        String content = text.substring(start, end);
        drafts.add(new ChunkDraft(content, section.headingPath(),
                ChunkingSupport.pageOf(pages, start, end), start, end));
    }

    private void mergeIntoPrevious(String text, Section section, List<PageSpan> pages, List<ChunkDraft> drafts) {
        ChunkDraft previous = drafts.remove(drafts.size() - 1);
        String content = text.substring(previous.charStart(), section.end());
        drafts.add(new ChunkDraft(content, previous.headingPath(),
                ChunkingSupport.pageOf(pages, previous.charStart(), section.end()),
                previous.charStart(), section.end()));
    }
}
