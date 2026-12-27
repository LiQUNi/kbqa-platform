package com.kbqa.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 一条证据：冻结在 {@code data/eval/evidence.jsonl}，行号与原文行区间一一对应。
 *
 * <p>{@code lineStart}/{@code lineEnd} 是相对 {@code docKey} 指向的原始文件的 1 起行号；
 * 检索指标要判断“某个 chunk 是否覆盖该证据”时，靠的是字符区间重叠，而不是相似度分数。
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record ProtocolEvidence(
        String evidenceId,
        String docKey,
        String versionLabel,
        List<String> sectionPath,
        int lineStart,
        int lineEnd,
        String excerptSha256,
        String excerpt,
        String factSummary,
        String supersedes
) {

    public ProtocolEvidence {
        sectionPath = sectionPath == null ? List.of() : List.copyOf(sectionPath);
    }
}
