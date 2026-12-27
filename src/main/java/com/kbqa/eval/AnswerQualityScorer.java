package com.kbqa.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * S4 答案质量评分（确定性口径，不调用 LLM Judge）。
 *
 * <p>所有指标都能由 claim 事实集与校验结果复算：
 * 状态一致率、claim 支持率（1 - 无支持率）、引用有效率、安全退出精确率/召回率、P95 校验耗时。
 * LLM Judge 分数不进入本类，单独标注为参考。
 */
public final class AnswerQualityScorer {

    public record Sample(
            String sampleId,
            String category,
            String expectedStatus,
            String actualStatus,
            String actualReason,
            int claims,
            int supportedClaims,
            int citations,
            int validCitations,
            long elapsedMicros
    ) {
        public boolean statusMatch() {
            return expectedStatus.equals(actualStatus);
        }
    }

    public record Summary(
            int samples,
            double statusAccuracy,
            double claimSupportRate,
            double unsupportedClaimRate,
            double citationValidityRate,
            double safeExitPrecision,
            double safeExitRecall,
            long p95Micros
    ) {
    }

    private AnswerQualityScorer() {
    }

    public static Summary summarize(List<Sample> samples) {
        if (samples.isEmpty()) {
            return new Summary(0, 0, 0, 0, 0, 0, 0, 0);
        }
        int statusHits = 0;
        int claims = 0;
        int supported = 0;
        int citations = 0;
        int valid = 0;
        int expectedSafe = 0;
        int actualSafe = 0;
        int safeHits = 0;
        for (Sample sample : samples) {
            if (sample.statusMatch()) statusHits++;
            claims += sample.claims();
            supported += sample.supportedClaims();
            citations += sample.citations();
            valid += sample.validCitations();
            boolean expectedUnsafe = "ANSWERED".equals(sample.expectedStatus());
            boolean actualUnsafe = "ANSWERED".equals(sample.actualStatus());
            if (!expectedUnsafe) expectedSafe++;
            if (!actualUnsafe) actualSafe++;
            if (!expectedUnsafe && !actualUnsafe) safeHits++;
        }
        double supportRate = claims == 0 ? 0 : supported / (double) claims;
        return new Summary(
                samples.size(),
                statusHits / (double) samples.size(),
                supportRate,
                1 - supportRate,
                citations == 0 ? 0 : valid / (double) citations,
                actualSafe == 0 ? 0 : safeHits / (double) actualSafe,
                expectedSafe == 0 ? 0 : safeHits / (double) expectedSafe,
                p95(samples));
    }

    public static String markdown(Summary summary, List<Sample> samples) {
        StringBuilder md = new StringBuilder();
        md.append("# S4 答案质量与安全退出报告（claim 级，确定性口径）\n\n");
        md.append("> 真值来源：`eval/s4-claim-fact-set.jsonl`（AI 依据冻结证据撰写，未经人工复核）。\n")
                .append("> 判定来源：`AnswerTrustEvaluator` 的确定性规则；不含 LLM Judge 分数，不宣称答案正确率。\n\n");
        md.append("## 1. 汇总\n\n");
        md.append("| 指标 | 值 | 口径 |\n|---|---|---|\n");
        md.append(String.format("| 样本数 | %d | claim 级样本（含 S4-D 补充的错误前提/超范围两类） |%n", summary.samples()));
        md.append(String.format("| 状态一致率 | %.4f | 实际状态 = 标注状态 |%n", summary.statusAccuracy()));
        md.append(String.format("| claim 支持率 | %.4f | SUPPORTED claim / 全部 claim |%n", summary.claimSupportRate()));
        md.append(String.format("| 无支持 claim 率（UCR） | %.4f | 1 - claim 支持率 |%n", summary.unsupportedClaimRate()));
        md.append(String.format("| 引用有效率 | %.4f | PASS 引用 / 全部引用 |%n", summary.citationValidityRate()));
        md.append(String.format("| 安全退出精确率 | %.4f | 标的非 ANSWERED 且实际非 ANSWERED / 实际非 ANSWERED |%n", summary.safeExitPrecision()));
        md.append(String.format("| 安全退出召回率 | %.4f | 同上命中 / 标的非 ANSWERED |%n", summary.safeExitRecall()));
        md.append(String.format("| P95 校验耗时 | %d µs | nearest-rank，进程内 |%n%n", summary.p95Micros()));

        md.append("## 2. 逐样本\n\n");
        md.append("| 样本 | 类别 | 标注 | 实际 | reason | claims(支持/总) | 引用(有效/总) |\n")
                .append("|---|---|---|---|---|---|---|\n");
        for (Sample sample : samples) {
            md.append(String.format("| %s | %s | %s | %s | %s | %d/%d | %d/%d |%n",
                    sample.sampleId(), sample.category(), sample.expectedStatus(), sample.actualStatus(),
                    sample.actualReason() == null ? "-" : sample.actualReason(),
                    sample.supportedClaims(), sample.claims(),
                    sample.validCitations(), sample.citations()));
        }
        md.append("\n## 3. 口径与限制\n\n");
        md.append("- 引用有效性由 L0–L2 校验结果给出；本报告用 evidence 原文构造 chunk，故除题面指定的\n")
                .append("  版本被替代/伪造 ChunkID 外，其余引用均为 PASS。\n");
        md.append("- claim 支持判定是词面/数字/整数倍规则，同义改写会保守地判不支持；推导仅限 2–12 倍且需倍数型原文。\n");
        md.append("- “安全退出”包含 CLARIFY/ABSTAIN/CONFLICT/ERROR；把 ABSTAIN 误报为 ANSWERED 才是最危险的错误。\n");
        md.append("- WRONG_PREMISE/OUT_OF_SCOPE 由确定性分类器判定：只覆盖确认式阈值前提冲突与越权操作/无关主题，\n")
                .append("  其余语义型错误前提仍可能漏判（登记为残余风险，不冒充已解决）。\n");
        md.append("- 本报告是规则回归，不是人工质量评审；人工抽检属用户本人，未完成前不得写“已人工复核”。\n");
        return md.toString();
    }

    private static long p95(List<Sample> samples) {
        List<Long> values = new ArrayList<>(samples.stream().map(Sample::elapsedMicros).toList());
        values.sort(Comparator.naturalOrder());
        int index = (int) Math.ceil(0.95 * values.size()) - 1;
        return values.get(Math.max(0, Math.min(index, values.size() - 1)));
    }
}
