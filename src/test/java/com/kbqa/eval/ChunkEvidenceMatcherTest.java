package com.kbqa.eval;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

/**
 * S1-AC-05 的映射对照：证据行区间 / chunk 序号都要能换算回原文的字符区间。
 *
 * <p>样例文本按字符手排：第 1 行 399 个 x，第 2 行 "EVIDENCE"，第 3 行 600 个 y。
 */
class ChunkEvidenceMatcherTest {

    @TempDir
    Path tempDir;

    private ChunkEvidenceMatcher matcher;
    private String text;

    @BeforeEach
    void setUp() throws IOException {
        text = "x".repeat(399) + "\n" + "EVIDENCE\n" + "y".repeat(600);
        Path file = tempDir.resolve("doc.md");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        matcher = new ChunkEvidenceMatcher(Map.of("demo/doc", file.toString()));
    }

    private ProtocolEvidence evidence(int lineStart, int lineEnd) {
        return new ProtocolEvidence("ev-demo", "demo/doc", "V1.0", List.of("demo"),
                lineStart, lineEnd, "0".repeat(64), "excerpt", "summary", null);
    }

    @Test
    void evidenceLineRangeMapsToCharRange() {
        // 第 2 行从字符 400 开始，第 3 行从 409 开始
        assertThat(matcher.evidenceRange(evidence(2, 2))).containsExactly(400, 409);
        assertThat(matcher.evidenceRange(evidence(1, 1))).containsExactly(0, 400);
        // 最后一行以文件尾结束
        assertThat(matcher.evidenceRange(evidence(3, 3))).containsExactly(409, text.length());
        assertThatThrownBy(() -> matcher.evidenceRange(evidence(4, 4)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("越界");
    }

    @Test
    void chunkRangeFollows500By100Window() {
        assertThat(matcher.chunkRange(1009, 0)).containsExactly(0, 500);
        assertThat(matcher.chunkRange(1009, 1)).containsExactly(400, 900);
        assertThat(matcher.chunkRange(1009, 2)).containsExactly(800, 1009);
        // 短文档只有 chunk 0，且覆盖全文
        assertThat(matcher.chunkRange(300, 0)).containsExactly(0, 300);
        assertThatThrownBy(() -> matcher.chunkRange(300, 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> matcher.chunkRange(1009, 3))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("超出原文长度");
    }

    @Test
    void overlapRatioIsIntersectionDividedByEvidenceLength() {
        // 证据 = 第 2 行（含换行）共 9 字：chunk0 [0,500) 与 chunk1 [400,900) 都完整覆盖
        assertThat(matcher.overlapRatio("demo/doc", 0, evidence(2, 2))).isEqualTo(1d);
        assertThat(matcher.overlapRatio("demo/doc", 1, evidence(2, 2))).isEqualTo(1d);
        assertThat(matcher.matches("demo/doc", 0, evidence(2, 2))).isTrue();

        // 证据 = 第 2–3 行，共 609 字：chunk1 覆盖 500/609≈0.820，chunk2 覆盖 209/609≈0.343
        assertThat(matcher.overlapRatio("demo/doc", 1, evidence(2, 3)))
                .isCloseTo(500d / 609d, within(1e-9));
        assertThat(matcher.overlapRatio("demo/doc", 2, evidence(2, 3)))
                .isCloseTo(209d / 609d, within(1e-9));
        assertThat(matcher.matches("demo/doc", 2, evidence(2, 3))).isFalse();
    }

    @Test
    void alignmentCheckCatchesWindowDrift() {
        assertThat(matcher.aligned("demo/doc", 0, text.substring(0, 500))).isTrue();
        assertThat(matcher.aligned("demo/doc", 1, text.substring(400, 900))).isTrue();
        assertThat(matcher.aligned("demo/doc", 0, "别的文本")).isFalse();
    }

    @Test
    void evidenceFromAnotherDocCannotBeMatched() {
        ProtocolEvidence other = new ProtocolEvidence("ev-other", "other/doc", "V1.0", List.of("other"),
                1, 1, "0".repeat(64), "excerpt", "summary", null);
        assertThatThrownBy(() -> matcher.overlapRatio("demo/doc", 0, other))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不能和");
    }
}
