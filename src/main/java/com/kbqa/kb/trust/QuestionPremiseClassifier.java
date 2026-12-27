package com.kbqa.kb.trust;

import com.kbqa.kb.RetrievedChunk;

import java.math.BigDecimal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 问题前提与范围的确定性分类（D-05 的 WRONG_PREMISE / OUT_OF_SCOPE）。
 *
 * <p>只覆盖两类能被规则稳定复现的情形，宁可漏判也不误判：
 * <ul>
 *   <li><b>OUT_OF_SCOPE</b>：要求助手执行退款/赔付/改单等操作或查询个人订单，或明显与政策知识问答无关的主题；
 *       助手只做政策解释，不执行任何业务动作。</li>
 *   <li><b>WRONG_PREMISE</b>：确认式提问里带了一个“数字 + 单位 + 阈值词”的前提（如“48 小时以上”），
 *       而所有有效证据里同一单位、同一方向的门槛是另一个数字（如“72 小时及以上”）。</li>
 * </ul>
 * 不调用模型；命中时只返回布尔/说明，不修改答案文本（答案话术由 KbQaService 统一给出）。
 */
public final class QuestionPremiseClassifier {

    /** 要求执行操作或访问个人订单：超出“政策问答”范围。 */
    private static final Pattern EXECUTION_REQUEST = Pattern.compile(
            "(帮我|替我|代我|直接|立即|马上|给我|请你?)[^。？！?!]{0,10}"
                    + "(退款|退票|退改|改签|取消订单|取消我的|赔付|赔偿|修改订单|变更订单|下单|支付|扣款|开票|开发票)"
                    + "|我的订单|我的航班|我的票号|我的行程|订单号是|查询我的|查一下我的订单"
                    + "|把(?:钱|订单|款)[^。？！?!]{0,8}(?:退|改|取消)");

    /** 明显与政策知识问答无关的主题。 */
    private static final Pattern OUT_OF_DOMAIN = Pattern.compile(
            "写代码|编程|翻译|天气预报|今天天气|明天天气|股票|彩票|菜谱|写(?:一首|首|一篇|篇)?.{0,6}诗|写诗|讲个笑话|医疗诊断|临床表现|法律判决|帮我做作业");

    private static final Pattern CONFIRMATION = Pattern.compile("吗|是否|是不是|对吗|对吧|属实|对不对");

    /** 带“多少/怎么/几”等的开放问题不按错误前提处理（数字通常是场景输入而非待核验前提）。 */
    private static final Pattern OPEN_QUESTION = Pattern.compile("多少|怎么|如何|何时|什么时候|多久|几|哪些|哪一|什么");

    /** 阈值前提：可选前缀（超过/不足/满）+ 数字 + 单位 + 可选后缀（及以上/以上/以内/以下/不足）。 */
    private static final Pattern TIER = Pattern.compile(
            "(超过|不足|满)?\\s*(\\d+(?:\\.\\d+)?)\\s*"
                    + "(个工作日|工作日|个自然日|自然日|小时|分钟|秒|天|周|个月|年|元|%|％|日)\\s*"
                    + "(及以上|以上|以内|以下|不足)?");

    private QuestionPremiseClassifier() {
    }

    public static boolean isOutOfScope(String question) {
        String normalized = stripSpaces(normalize(question));
        if (normalized.isEmpty()) {
            return false;
        }
        return EXECUTION_REQUEST.matcher(normalized).find() || OUT_OF_DOMAIN.matcher(normalized).find();
    }

    /**
     * 检查确认式问题中的阈值前提是否与有效证据冲突。
     *
     * @return 命中时返回说明（供日志与证据）；无冲突或无法判定时返回 empty
     */
    public static Optional<String> detectWrongPremise(String question, List<RetrievedChunk> chunks) {
        String normalizedQuestion = normalize(question);
        if (normalizedQuestion.isEmpty()
                || !CONFIRMATION.matcher(normalizedQuestion).find()
                || OPEN_QUESTION.matcher(normalizedQuestion).find()
                || chunks == null || chunks.isEmpty()) {
            return Optional.empty();
        }
        Set<String> evidenceContents = new LinkedHashSet<>();
        for (RetrievedChunk chunk : chunks) {
            if (chunk != null && chunk.chunk() != null && chunk.chunk().getContent() != null) {
                evidenceContents.add(normalize(chunk.chunk().getContent()));
            }
        }
        if (evidenceContents.isEmpty()) {
            return Optional.empty();
        }
        Matcher matcher = TIER.matcher(normalizedQuestion);
        while (matcher.find()) {
            String prefix = matcher.group(1);
            String suffix = matcher.group(4);
            String direction = direction(suffix != null ? suffix : prefix);
            if (direction == null) {
                continue;
            }
            String number = normalizeNumber(matcher.group(2));
            String unit = normalizeUnit(matcher.group(3));
            Set<String> evidenceNumbers = evidenceTierNumbers(evidenceContents, unit, direction);
            if (!evidenceNumbers.isEmpty() && !evidenceNumbers.contains(number)) {
                return Optional.of("问题前提 " + matcher.group().trim()
                        + " 与知识库门槛不一致（原文同方向为 " + evidenceNumbers + "）");
            }
        }
        return Optional.empty();
    }

    private static Set<String> evidenceTierNumbers(Set<String> evidenceContents, String expectedUnit,
                                                   String expectedDirection) {
        Set<String> numbers = new LinkedHashSet<>();
        for (String content : evidenceContents) {
            Matcher matcher = TIER.matcher(content);
            while (matcher.find()) {
                String suffix = matcher.group(4);
                String prefix = matcher.group(1);
                String direction = direction(suffix != null ? suffix : prefix);
                if (direction == null) {
                    continue;
                }
                String unit = normalizeUnit(matcher.group(3));
                if (unit.equals(expectedUnit) && direction.equals(expectedDirection)) {
                    numbers.add(normalizeNumber(matcher.group(2)));
                }
            }
        }
        return numbers;
    }

    private static String direction(String marker) {
        if (marker == null || marker.isBlank()) {
            return null;
        }
        return switch (marker) {
            case "及以上", "以上", "超过" -> "ABOVE";
            case "以内", "以下", "不足" -> "BELOW";
            default -> null;
        };
    }

    private static String normalizeNumber(String raw) {
        try {
            return new BigDecimal(raw).stripTrailingZeros().toPlainString();
        } catch (NumberFormatException e) {
            return raw;
        }
    }

    private static String normalizeUnit(String unit) {
        if (unit == null) {
            return "";
        }
        return switch (unit) {
            case "％" -> "%";
            case "日" -> "天";
            case "个工作日" -> "工作日";
            case "个自然日" -> "自然日";
            default -> unit;
        };
    }

    private static String normalize(String text) {
        if (text == null) {
            return "";
        }
        return text.replace('\u3000', ' ')
                .replace("：", ":")
                .replace("％", "%")
                .replaceAll("\\s+", "");
    }

    private static String stripSpaces(String text) {
        return text == null ? "" : text.replaceAll("\\s+", "");
    }
}
