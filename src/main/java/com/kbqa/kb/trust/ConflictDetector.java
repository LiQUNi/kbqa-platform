package com.kbqa.kb.trust;

import com.kbqa.kb.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 同权威互斥检测（D-05：冲突转人工，不合成、不择优）。
 *
 * <p>判定条件全部确定性：两条候选分属不同文档、各自与 claim 有 ≥4 字公共中文片段（锚点），
 * 且同一单位下的数值集合不同。只有这三条同时成立才报冲突，避免“不同主题数字不同”被误判。
 */
@Component
public class ConflictDetector {

    private static final int MIN_ANCHOR = 4;

    public record Conflict(String anchor, Map<String, Set<String>> valuesByDocument) {
    }

    public Optional<Conflict> detect(ClaimExtractor.ExtractedClaim claim, List<RetrievedChunk> chunks) {
        if (claim.numbers().isEmpty() || chunks == null || chunks.size() < 2) {
            return Optional.empty();
        }
        Set<String> claimUnits = units(claim.numbers());
        Map<String, Set<String>> valuesByDocument = new LinkedHashMap<>();
        Map<String, String> anchors = new LinkedHashMap<>();
        for (RetrievedChunk retrieved : chunks) {
            if (retrieved == null || retrieved.chunk() == null || retrieved.chunk().getContent() == null) {
                continue;
            }
            String content = retrieved.chunk().getContent();
            String anchor = longestCommonCjk(claim.cjk(), ClaimExtractor.cjkOnly(content));
            if (anchor.length() < MIN_ANCHOR) {
                continue;
            }
            Set<String> values = valuesWithUnits(ClaimExtractor.numbersIn(content), claimUnits);
            if (values.isEmpty()) {
                continue;
            }
            String documentId = retrieved.chunk().getDocumentId();
            valuesByDocument.computeIfAbsent(documentId, key -> new LinkedHashSet<>()).addAll(values);
            anchors.putIfAbsent(documentId, anchor);
        }
        if (valuesByDocument.size() < 2) {
            return Optional.empty();
        }
        Set<Set<String>> distinct = new LinkedHashSet<>(valuesByDocument.values());
        if (distinct.size() < 2) {
            return Optional.empty();
        }
        String anchor = anchors.values().iterator().next();
        return Optional.of(new Conflict(anchor, valuesByDocument));
    }

    private static Set<String> units(Set<String> numbers) {
        Set<String> units = new LinkedHashSet<>();
        for (String number : numbers) {
            units.add(unit(number));
        }
        return units;
    }

    private static Set<String> valuesWithUnits(Set<String> numbers, Set<String> units) {
        Set<String> values = new LinkedHashSet<>();
        for (String number : numbers) {
            if (units.contains(unit(number))) {
                values.add(number);
            }
        }
        return values;
    }

    static String unit(String number) {
        return number.replaceAll("[0-9.:]", "");
    }

    /** 最长公共中文子串（忽略数字与标点）；用于判断两条材料是否在讲同一件事。 */
    static String longestCommonCjk(String left, String right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) {
            return "";
        }
        int[][] dp = new int[left.length() + 1][right.length() + 1];
        int bestLength = 0;
        int bestEnd = 0;
        for (int i = 1; i <= left.length(); i++) {
            for (int j = 1; j <= right.length(); j++) {
                if (left.charAt(i - 1) == right.charAt(j - 1)) {
                    dp[i][j] = dp[i - 1][j - 1] + 1;
                    if (dp[i][j] > bestLength) {
                        bestLength = dp[i][j];
                        bestEnd = i;
                    }
                }
            }
        }
        return left.substring(bestEnd - bestLength, bestEnd);
    }
}
