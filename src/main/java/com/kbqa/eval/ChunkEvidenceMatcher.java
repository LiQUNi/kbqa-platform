package com.kbqa.eval;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 把“检索到的 chunk”和“标注证据”对齐到<b>同一份原文的字符区间</b>，用重叠率判断是否命中。
 *
 * <p>为什么不看相似度：相似度只能说明“像”，不能说明“覆盖了这条证据”。
 * 证据在 {@code evidence.jsonl} 里是行区间，chunk 是按固定窗口切出来的字符区间，
 * 两者都落在同一个 md 文件上，因此可以直接算交集。
 *
 * <p>窗口参数必须和 {@link com.kbqa.kb.KnowledgeBaseService} 的实现一致
 * （500 字窗口、100 字重叠，即步长 400）。调用方应先做一次内容对齐自检
 * （chunk 文本 == 原文对应区间），参数漂移会立刻暴露，而不是悄悄改变 Recall。
 */
public final class ChunkEvidenceMatcher {

    public static final int CHUNK_SIZE = 500;
    public static final int CHUNK_OVERLAP = 100;
    /** chunk 与证据区间的重叠长度 / 证据长度；≥ 该比例才算命中。 */
    public static final double MIN_OVERLAP_RATIO = 0.5;

    private final Map<String, Path> files;
    private final Map<String, String> texts = new HashMap<>();

    public ChunkEvidenceMatcher(Map<String, String> docPaths) {
        Map<String, Path> resolved = new HashMap<>();
        docPaths.forEach((docKey, path) -> resolved.put(docKey, Path.of(path)));
        this.files = Map.copyOf(resolved);
    }

    public String text(String docKey) {
        return texts.computeIfAbsent(docKey, key -> {
            Path path = files.get(key);
            if (path == null) {
                throw new IllegalArgumentException("未登记的 docKey: " + key);
            }
            try {
                return Files.readString(path, StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new UncheckedIOException("读取语料失败: " + path.toAbsolutePath(), e);
            }
        });
    }

    /** 证据行区间 → 原文字符区间 [start, end)。 */
    public int[] evidenceRange(ProtocolEvidence evidence) {
        String text = text(evidence.docKey());
        List<Integer> lineStarts = new ArrayList<>();
        lineStarts.add(0);
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                lineStarts.add(i + 1);
            }
        }
        if (evidence.lineStart() < 1 || evidence.lineEnd() < evidence.lineStart()
                || evidence.lineEnd() > lineStarts.size()) {
            throw new IllegalArgumentException("证据 " + evidence.evidenceId() + " 行区间越界: "
                    + evidence.lineStart() + "-" + evidence.lineEnd() + "，文件共 " + lineStarts.size() + " 行");
        }
        int start = lineStarts.get(evidence.lineStart() - 1);
        int end = evidence.lineEnd() < lineStarts.size() ? lineStarts.get(evidence.lineEnd()) : text.length();
        return new int[]{start, end};
    }

    /** chunk 序号 → 原文字符区间 [start, end)，与固定窗口切分保持一致。 */
    public int[] chunkRange(int textLength, int chunkIndex) {
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("chunkIndex 不能为负: " + chunkIndex);
        }
        if (textLength <= CHUNK_SIZE) {
            if (chunkIndex != 0) {
                throw new IllegalArgumentException("短文档只有 chunk 0，实际 " + chunkIndex);
            }
            return new int[]{0, textLength};
        }
        int start = chunkIndex * (CHUNK_SIZE - CHUNK_OVERLAP);
        if (start >= textLength) {
            throw new IllegalArgumentException("chunkIndex " + chunkIndex + " 超出原文长度 " + textLength);
        }
        return new int[]{start, Math.min(start + CHUNK_SIZE, textLength)};
    }

    public double overlapRatio(String docKey, int chunkIndex, ProtocolEvidence evidence) {
        if (!docKey.equals(evidence.docKey())) {
            throw new IllegalArgumentException("证据 " + evidence.evidenceId()
                    + " 属于 " + evidence.docKey() + "，不能和 " + docKey + " 的 chunk 比较");
        }
        String text = text(docKey);
        int[] chunk = chunkRange(text.length(), chunkIndex);
        int[] target = evidenceRange(evidence);
        int intersection = Math.max(0, Math.min(chunk[1], target[1]) - Math.max(chunk[0], target[0]));
        int evidenceLength = target[1] - target[0];
        if (evidenceLength <= 0) {
            throw new IllegalStateException("证据 " + evidence.evidenceId() + " 字符区间为空");
        }
        return (double) intersection / evidenceLength;
    }

    public boolean matches(String docKey, int chunkIndex, ProtocolEvidence evidence) {
        return overlapRatio(docKey, chunkIndex, evidence) >= MIN_OVERLAP_RATIO;
    }

    /** 结构切分：chunk 自带原文区间 [charStart, charEnd)，直接与证据行区间求重叠率。 */
    public double overlapRatio(String docKey, int charStart, int charEnd, ProtocolEvidence evidence) {
        if (!docKey.equals(evidence.docKey())) {
            throw new IllegalArgumentException("证据 " + evidence.evidenceId()
                    + " 属于 " + evidence.docKey() + "，不能和 " + docKey + " 的 chunk 比较");
        }
        int[] target = evidenceRange(evidence);
        int intersection = Math.max(0, Math.min(charEnd, target[1]) - Math.max(charStart, target[0]));
        int evidenceLength = target[1] - target[0];
        if (evidenceLength <= 0) {
            throw new IllegalStateException("证据 " + evidence.evidenceId() + " 字符区间为空");
        }
        return (double) intersection / evidenceLength;
    }

    public boolean matches(String docKey, int charStart, int charEnd, ProtocolEvidence evidence) {
        return overlapRatio(docKey, charStart, charEnd, evidence) >= MIN_OVERLAP_RATIO;
    }

    /** 对齐自检：库里的 chunk 文本必须等于原文对应区间的子串，否则窗口参数或编码已漂移。 */
    public boolean aligned(String docKey, int chunkIndex, String chunkContent) {
        String text = text(docKey);
        int[] range = chunkRange(text.length(), chunkIndex);
        return text.substring(range[0], range[1]).equals(chunkContent);
    }

    /** 结构切分的对齐自检：直接使用 chunk 记录的原文区间。 */
    public boolean aligned(String docKey, int charStart, int charEnd, String chunkContent) {
        String text = text(docKey);
        if (charStart < 0 || charEnd > text.length() || charEnd < charStart) {
            return false;
        }
        return text.substring(charStart, charEnd).equals(chunkContent);
    }
}
