package com.kbqa.kb.trust;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从答案文本里抽取“事实点”（claim），并抽出其中的数字/期限与措辞标记。
 *
 * <p>刻意使用确定性规则而不是第二个 LLM：LLM 抽取的 claim 无法复算，也不能作为验收真值。
 * 规则只覆盖“带数字/期限/条件的陈述句”，对纯叙述句不制造 claim。
 */
@Component
public class ClaimExtractor {

    /** 数字 + 可选单位；HH:MM 单独一支（时间点）。 */
    static final Pattern NUMBER_TOKEN = Pattern.compile(
            "(?<![0-9])(?:[0-9]{1,2}:[0-9]{2}"
                    + "|[0-9]+(?:\\.[0-9]+)?\\s*(?:%|％|个工作日|工作日|个自然日|自然日|小时|分钟|秒|天|周|个月|月|年|公斤|人次|名|次|张|元|日|时)?)");

    static final Pattern CJK = Pattern.compile("[\\u4E00-\\u9FFF]+");

    private static final Set<String> ABSOLUTE_MARKERS = Set.of(
            "任何情况", "任何情况下", "所有情况", "所有情况下", "一律", "无一例外", "全部情况", "无论");

    private static final Set<String> CONDITIONAL_MARKERS = Set.of(
            "取决于", "视", "根据", "需确认", "需根据", "待确认");

    private static final Set<String> TIERED_MARKERS = Set.of("及以上", "以上", "以下", "不足", "至", "以内");

    private static final List<String> NON_FACT_MARKERS = List.of(
            "回答生成失败", "AI 返回了空回复", "请稍后重试", "抱歉", "没有找到", "未找到", "无法依据当前知识库");

    /**
     * 结论性动词：即使句子里没有数字，也可能是一条“可被证据反证”的事实陈述
     * （例如“另行赔付全部住宿费”）。只有命中这些词才纳入 claim，避免把客套话当事实。
     */
    private static final List<String> CONCLUSION_MARKERS = List.of(
            "赔付", "补偿", "退款", "免收", "收取", "全额", "不收取", "不退", "可享", "上限", "最高", "免费改");

    /** 附加型标记：只有“另行/额外/此外”这类并列补充句才单独成 claim，避免把主句拆碎。 */
    private static final List<String> ADDITIVE_MARKERS = List.of(
            "另行", "额外", "此外", "同时", "另需", "并需", "还可", "另可");

    /** 一条抽取出的 claim。 */
    public record ExtractedClaim(String claimId, String text, Set<String> numbers, String cjk) {
    }

    public List<ExtractedClaim> extract(String answer) {
        List<ExtractedClaim> claims = new ArrayList<>();
        if (answer == null || answer.isBlank()) {
            return claims;
        }
        int index = 0;
        for (String raw : answer.split("[。！？!?；;\\n]+")) {
            String sentence = raw.trim();
            if (sentence.length() < 6 || isNonFact(sentence)) {
                continue;
            }
            // 去掉正文里的引用标记 [1]，否则会被当成数字事实点
            String cleaned = sentence.replaceAll("[\\[【]\\s*\\d+\\s*[\\]】]", "");
            Set<String> numbers = numbersIn(cleaned);
            String cjk = cjkOnly(cleaned);
            // 只有“带数字/期限”“明确条件措辞”或“结论性动词”的句子才算事实点，避免把客套话当 claim
            if (numbers.isEmpty() && !hasAbsoluteMarker(sentence) && !hasConditionalPhrasing(sentence)
                    && !hasConclusionMarker(sentence)) {
                continue;
            }
            claims.add(new ExtractedClaim("c" + (++index), sentence, numbers, cjk));
            // 分句补充：同一句里用逗号并列的“无数值结论”也要单独成为 claim，
            // 否则“退款 + 另行赔付全部住宿费”这类句子会因为前半句有数字而整体被判支持。
            for (String part : sentence.split("[，,]")) {
                String clause = part.trim();
                if (clause.length() < 6 || clause.equals(sentence) || isNonFact(clause)) {
                    continue;
                }
                if (!numbersIn(clause).isEmpty()) {
                    continue;
                }
                if (!hasAdditiveMarker(clause) || !hasConclusionMarker(clause)) {
                    continue;
                }
                claims.add(new ExtractedClaim("c" + (++index), clause, Set.of(), cjkOnly(clause)));
            }
        }
        return claims;
    }

    public static boolean hasAbsoluteMarker(String text) {
        return ABSOLUTE_MARKERS.stream().anyMatch(text::contains);
    }

    public static boolean hasConditionalPhrasing(String text) {
        return CONDITIONAL_MARKERS.stream().anyMatch(text::contains);
    }

    public static boolean hasTieredMarker(String text) {
        return TIERED_MARKERS.stream().anyMatch(text::contains);
    }

    public static boolean hasConclusionMarker(String text) {
        return CONCLUSION_MARKERS.stream().anyMatch(text::contains);
    }

    public static boolean hasAdditiveMarker(String text) {
        return ADDITIVE_MARKERS.stream().anyMatch(text::contains);
    }

    public static Set<String> numbersIn(String text) {
        Set<String> numbers = new LinkedHashSet<>();
        Matcher matcher = NUMBER_TOKEN.matcher(normalize(text));
        while (matcher.find()) {
            String token = matcher.group();
            if (!token.isBlank()) {
                numbers.add(token.trim());
            }
        }
        return numbers;
    }

    /** 去掉所有空白（含全角空格），统一全角百分号与冒号。 */
    public static String normalize(String text) {
        if (text == null) return "";
        return text.replace('\u3000', ' ')
                .replace("：", ":")
                .replace("％", "%")
                .replaceAll("\\s+", "");
    }

    public static String cjkOnly(String text) {
        StringBuilder sb = new StringBuilder();
        Matcher matcher = CJK.matcher(text == null ? "" : text);
        while (matcher.find()) {
            sb.append(matcher.group());
        }
        return sb.toString();
    }

    /** CJK 二元组集合，用于无数字 claim 的粗略语义重合判定。 */
    public static Set<String> bigrams(String cjk) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= cjk.length(); i++) {
            grams.add(cjk.substring(i, i + 2));
        }
        return grams;
    }

    private boolean isNonFact(String sentence) {
        return NON_FACT_MARKERS.stream().anyMatch(sentence::contains);
    }
}
