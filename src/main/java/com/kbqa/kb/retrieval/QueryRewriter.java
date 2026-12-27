package com.kbqa.kb.retrieval;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 条件保持的规则改写（D-04 冻结：{@code rule-v1}）。
 *
 * <p>只处理追问（开头/结尾出现追问题记），最多引用上一条用户消息；改写结果必须包含原问题的
 * 全部条件项（数字、时间、金额、百分号、政策编号），且不得新增否定词，否则回退原 query。
 * 历史为空、开关关闭、非追问一律不改写。改写只用于检索 query，Prompt 仍用原问题 + 历史。
 *
 * <p>这是确定性规则，不调用任何外部模型；已知局限：条件项按字面包含判定，不做同义/指代消解。
 */
@Component
public class QueryRewriter {

    public static final String VERSION = "rule-v1";

    static final List<String> FOLLOW_UP_MARKERS = List.of("那", "那么", "这个", "该", "它", "还有", "如果", "呢");
    static final List<String> NEGATION_WORDS = List.of("不", "无", "未", "非", "不得", "除外");

    static final String FALLBACK_DISABLED = "disabled";
    static final String FALLBACK_NO_HISTORY = "no-history";
    static final String FALLBACK_NOT_FOLLOW_UP = "no-follow-up-marker";
    static final String FALLBACK_CONDITION_DAMAGE = "condition-damage";

    /** 条件项模式，按“具体 → 泛化”排列；重叠时保留先命中的更长片段。 */
    private static final List<Pattern> CONDITION_PATTERNS = List.of(
            Pattern.compile("\\d{4}[-/]\\d{1,2}[-/]\\d{1,2}"),
            Pattern.compile("\\d{1,2}:\\d{2}"),
            Pattern.compile("[¥￥$]\\s*\\d+(?:\\.\\d+)?"),
            Pattern.compile("\\d+(?:\\.\\d+)?\\s*(?:万元|元|块)"),
            Pattern.compile("\\d+(?:\\.\\d+)?\\s*%"),
            Pattern.compile("\\d+\\s*(?:个工作日|工作日|天|日|小时|分钟|个月|年|周)"),
            Pattern.compile("[A-Za-z]{1,6}[-_]?\\d{2,}"),
            Pattern.compile("\\d+(?:\\.\\d+)?"));

    private final boolean enabled;

    public QueryRewriter(@Value("${agent.kb.rewrite.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    public boolean enabled() {
        return enabled;
    }

    public record Result(String originalQuery, String rewrittenQuery, boolean applied, String version,
                         String conversationId, String previousMessageId, String fallbackReason) {
    }

    /**
     * @param question            当前问题（原 query）
     * @param previousUserMessage 同会话、同用户的上一条用户消息（调用方负责归属校验），可为 null
     */
    public Result rewrite(String question, String previousUserMessage, String conversationId, String previousMessageId) {
        String original = question == null ? "" : question.trim();
        if (!enabled) {
            return notApplied(original, conversationId, previousMessageId, FALLBACK_DISABLED);
        }
        if (previousUserMessage == null || previousUserMessage.isBlank()) {
            return notApplied(original, conversationId, previousMessageId, FALLBACK_NO_HISTORY);
        }
        if (!isFollowUp(original)) {
            return notApplied(original, conversationId, previousMessageId, FALLBACK_NOT_FOLLOW_UP);
        }
        String rewritten = previousUserMessage.trim() + "\n" + original;
        if (conditionDamage(original, rewritten)) {
            return notApplied(original, conversationId, previousMessageId, FALLBACK_CONDITION_DAMAGE);
        }
        return new Result(original, rewritten, true, VERSION, conversationId, previousMessageId, null);
    }

    private Result notApplied(String original, String conversationId, String previousMessageId, String reason) {
        return new Result(original, original, false, VERSION, conversationId, previousMessageId, reason);
    }

    /** 追问判定：开头或结尾出现冻结的追问题记。 */
    static boolean isFollowUp(String question) {
        if (question == null) return false;
        String trimmed = question.trim();
        for (String marker : FOLLOW_UP_MARKERS) {
            if (trimmed.startsWith(marker) || trimmed.endsWith(marker)) return true;
        }
        return false;
    }

    /** 条件保持校验：原问题条件必须全部保留，且不得新增否定词（S3-AC-04 的评测也直接复用这条规则）。 */
    public static boolean conditionDamage(String original, String rewritten) {
        for (String condition : conditions(original)) {
            if (!rewritten.contains(condition)) return true;
        }
        List<String> originalNegations = negations(original);
        for (String negation : negations(rewritten)) {
            if (!originalNegations.contains(negation)) return true;
        }
        return false;
    }

    /** 抽取条件项（去重、按出现位置排序）；重叠片段只保留先命中的更长项。 */
    static List<String> conditions(String text) {
        if (text == null || text.isBlank()) return List.of();
        record Span(int start, int end, String value) {
        }
        List<Span> accepted = new ArrayList<>();
        for (Pattern pattern : CONDITION_PATTERNS) {
            Matcher matcher = pattern.matcher(text);
            while (matcher.find()) {
                boolean overlaps = accepted.stream()
                        .anyMatch(span -> matcher.start() < span.end() && span.start() < matcher.end());
                if (!overlaps) {
                    accepted.add(new Span(matcher.start(), matcher.end(), matcher.group().trim()));
                }
            }
        }
        Set<String> ordered = new LinkedHashSet<>();
        accepted.stream()
                .sorted(Comparator.comparingInt(Span::start))
                .forEach(span -> ordered.add(span.value()));
        return List.copyOf(ordered);
    }

    static List<String> negations(String text) {
        List<String> found = new ArrayList<>();
        if (text == null) return found;
        for (String word : NEGATION_WORDS) {
            if (text.contains(word)) found.add(word);
        }
        return found;
    }
}
