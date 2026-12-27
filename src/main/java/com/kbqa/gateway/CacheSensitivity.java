package com.kbqa.gateway;

import java.util.regex.Pattern;

/**
 * 语义缓存的问题敏感性判定（D-07 §7）。
 *
 * <p>语义缓存的风险不是"命中率低"，而是"命中了不该命中的问题"：金额、日期、否定词
 * 一旦被近义问题复用，答案就是错的，而且用户很难察觉。这里选择<b>宁可少缓存</b>：
 * 命中这些条件的问题直接不走缓存。
 */
public final class CacheSensitivity {

    /** 金额/价格/折扣：¥199、199 元、8 折、30%。 */
    private static final Pattern AMOUNT = Pattern.compile(
            "([¥￥]\\s*\\d)|(\\d+(\\.\\d+)?\\s*(元|块|万元|折|%|％))");

    /** 日期/时效：2026-12-27、12月27日、今天/明天/本周/最近7天、生效/截止/有效期。 */
    private static final Pattern DATE = Pattern.compile(
            "\\d{4}-\\d{1,2}-\\d{1,2}|\\d{1,2}月\\d{1,2}日|\\d{1,2}/\\d{1,2}"
                    + "|今天|明天|昨天|后天|本周|下周|上周|最近\\s*\\d+\\s*(天|日|小时)"
                    + "|生效|截止|有效期|到期");

    /** 否定：不/未/没/除…外/非。 */
    private static final Pattern NEGATION = Pattern.compile("[不未没]|除.{0,12}外");

    /** 版本/标准：最新/新规/现行/旧版/修订。 */
    private static final Pattern VERSION = Pattern.compile("最新|新规|现行|旧版|旧规|修订|更新后");

    private CacheSensitivity() {
    }

    /** 只有"不含敏感条件"的问题才允许读写语义缓存。 */
    public static boolean isCacheable(String question) {
        String reason = sensitiveReason(question);
        return reason == null;
    }

    /** 返回命中的敏感类别（null 表示可缓存），用于日志与证据，不返回给终端用户。 */
    public static String sensitiveReason(String question) {
        if (question == null || question.isBlank()) {
            return "EMPTY";
        }
        if (AMOUNT.matcher(question).find()) {
            return "AMOUNT";
        }
        if (DATE.matcher(question).find()) {
            return "DATE";
        }
        if (NEGATION.matcher(question).find()) {
            return "NEGATION";
        }
        if (VERSION.matcher(question).find()) {
            return "VERSION";
        }
        return null;
    }
}
