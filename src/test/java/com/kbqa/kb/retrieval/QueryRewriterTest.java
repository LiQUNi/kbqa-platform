package com.kbqa.kb.retrieval;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * rule-v1：只处理追问、最多引用上一条用户消息、条件保持（含否定不新增），失败回原 query。
 */
class QueryRewriterTest {

    private static final String PREVIOUS = "退款申请需要在多少小时内提交";
    private static final String PREVIOUS_ID = "msg-prior";

    @Test
    void rewritesFollowUpWithPreviousUserMessage() {
        QueryRewriter.Result result = new QueryRewriter(true)
                .rewrite("那超过72小时呢", PREVIOUS, "conv-1", PREVIOUS_ID);

        assertTrue(result.applied());
        assertEquals("rule-v1", result.version());
        assertEquals("那超过72小时呢", result.originalQuery());
        assertEquals(PREVIOUS + "\n" + "那超过72小时呢", result.rewrittenQuery());
        assertEquals("conv-1", result.conversationId());
        assertEquals(PREVIOUS_ID, result.previousMessageId());
        assertNull(result.fallbackReason());
    }

    @Test
    void doesNotRewriteWithoutFollowUpMarker() {
        QueryRewriter.Result result = new QueryRewriter(true)
                .rewrite("退款时限是多少", PREVIOUS, "conv-1", PREVIOUS_ID);

        assertFalse(result.applied());
        assertEquals(QueryRewriter.FALLBACK_NOT_FOLLOW_UP, result.fallbackReason());
        assertEquals("退款时限是多少", result.rewrittenQuery());
    }

    @Test
    void doesNotRewriteWithoutHistory() {
        QueryRewriter.Result result = new QueryRewriter(true)
                .rewrite("那超过72小时呢", null, "conv-1", null);

        assertFalse(result.applied());
        assertEquals(QueryRewriter.FALLBACK_NO_HISTORY, result.fallbackReason());
        assertEquals("那超过72小时呢", result.rewrittenQuery());
    }

    @Test
    void disabledNeverRewrites() {
        QueryRewriter.Result result = new QueryRewriter(false)
                .rewrite("那超过72小时呢", PREVIOUS, "conv-1", PREVIOUS_ID);

        assertFalse(result.applied());
        assertEquals(QueryRewriter.FALLBACK_DISABLED, result.fallbackReason());
    }

    @Test
    void previousMessageAddingNegationIsConditionDamage() {
        // 上一条含“未”，改写后引入了原 query 没有的否定条件 → 条件损伤，回退原 query
        QueryRewriter.Result result = new QueryRewriter(true)
                .rewrite("那超过72小时呢", "未收到货物可以退款吗", "conv-1", PREVIOUS_ID);

        assertFalse(result.applied());
        assertEquals(QueryRewriter.FALLBACK_CONDITION_DAMAGE, result.fallbackReason());
        assertEquals("那超过72小时呢", result.rewrittenQuery());
    }

    @Test
    void sameNegationInBothTurnsIsNotDamage() {
        QueryRewriter.Result result = new QueryRewriter(true)
                .rewrite("那不得退款的情形呢", "不得退款的情形有哪些", "conv-1", PREVIOUS_ID);

        assertTrue(result.applied());
        assertNull(result.fallbackReason());
    }

    @Test
    void conditionsCoverNumbersTimesAmountsPercentAndPolicyNumbers() {
        List<String> conditions = QueryRewriter.conditions(
                "政策 P-2024 规定 2024-01-01 起 72 小时内提交，金额 100 元，比例 30%，另 15 天复核");

        assertTrue(conditions.contains("P-2024"), conditions.toString());
        assertTrue(conditions.contains("2024-01-01"), conditions.toString());
        assertTrue(conditions.contains("72 小时"), conditions.toString());
        assertTrue(conditions.contains("100 元"), conditions.toString());
        assertTrue(conditions.contains("30%"), conditions.toString());
        assertTrue(conditions.contains("15 天"), conditions.toString());
        assertTrue(QueryRewriter.conditions("没有数字的问题").isEmpty());
    }

    @Test
    void negationExtractionCoversFrozenWords() {
        List<String> negations = QueryRewriter.negations("未收到货物不得退款，除外情形无补偿");

        assertTrue(negations.contains("未"));
        assertTrue(negations.contains("不得"));
        assertTrue(negations.contains("不"));
        assertTrue(negations.contains("除外"));
        assertTrue(negations.contains("无"));
    }
}
