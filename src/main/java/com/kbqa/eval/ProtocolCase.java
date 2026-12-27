package com.kbqa.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.util.List;

/**
 * 新数据协议（{@code s1-annotation-v1} / {@code s1-metrics-v1}）的一条用例。
 *
 * <p>与旧的 {@link EvalCase}（snake_case + {@code space_id}）刻意分开：
 * 旧格式仍被 {@link EvalRunner} 读取，本记录只服务新协议，字段名与冻结的 JSONL 完全一致。
 *
 * @param turns 多轮用例的逐轮提问；单轮为 null
 * @param expectedRefusalReason 拒答原因（不可答用例才有）
 */
@JsonIgnoreProperties(ignoreUnknown = false)
public record ProtocolCase(
        String id,
        String question,
        String spaceKey,
        boolean answerable,
        List<String> referenceFacts,
        List<String> forbiddenFacts,
        List<String> evidenceIds,
        List<String> docKeys,
        List<String> tags,
        String split,
        String source,
        int annotationRevision,
        String revisionNote,
        String expectedRefusalReason,
        List<String> turns
) {

    public ProtocolCase {
        referenceFacts = referenceFacts == null ? List.of() : List.copyOf(referenceFacts);
        forbiddenFacts = forbiddenFacts == null ? List.of() : List.copyOf(forbiddenFacts);
        evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        docKeys = docKeys == null ? List.of() : List.copyOf(docKeys);
        tags = tags == null ? List.of() : List.copyOf(tags);
        turns = turns == null ? null : List.copyOf(turns);
    }

    public boolean multiTurn() {
        return turns != null && turns.size() >= 2;
    }
}
