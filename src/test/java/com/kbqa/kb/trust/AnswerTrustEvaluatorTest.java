package com.kbqa.kb.trust;

import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 答案可信判定：覆盖 ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR 五类，且每条判定都能指向具体 claim/失败码。
 *
 * <p>引用校验在这里被 mock 成“有效/失效”两种，以单独验证 claim 支持性与冲突规则；
 * L0–L2 的真实校验在 {@link CitationValidatorTest}。
 */
class AnswerTrustEvaluatorTest {

    private CitationValidator validator;
    private AnswerTrustEvaluator evaluator;

    @BeforeEach
    void setUp() {
        validator = mock(CitationValidator.class);
        when(validator.validateForUser(any(), any(), any()))
                .thenAnswer(inv -> {
                    RetrievedChunk chunk = inv.getArgument(2);
                    return CitationValidation.ok(chunk.chunk().getId(), chunk.chunk().getVersionId());
                });
        evaluator = new AnswerTrustEvaluator(validator, new ClaimExtractor(), new ConflictDetector());
    }

    @Test
    void supportedNumericAnswerIsAnswered() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1", "出发前 72 小时及以上提出退改：免收平台服务费。");
        AnswerTrustEvaluator.Verdict verdict = evaluate(
                "出发前 72 小时及以上提出退改，免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(verdict.reason()).isNull();
        assertThat(verdict.claims()).hasSize(1);
        assertThat(verdict.claims().get(0).support()).isEqualTo(ClaimEdge.SUPPORTED);
        assertThat(verdict.claims().get(0).chunkId()).isEqualTo("chunk-1");
    }

    @Test
    void unsupportedExtraFactForcesAbstain() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1", "无法安排时全额退款，并额外补偿首晚房费的 100%。");
        AnswerTrustEvaluator.Verdict verdict = evaluate(
                "无法安排时全额退款，补偿首晚房费的 100%，并另行赔付全部住宿费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_UNSUPPORTED_CLAIM);
        assertThat(verdict.claims()).anyMatch(claim -> ClaimEdge.UNSUPPORTED.equals(claim.support()));
    }

    @Test
    void conditionExpansionIsRejected() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1",
                "出发前 72 小时及以上提出退改：免收平台服务费。出发前 48 小时至不足 72 小时：收取订单金额 10% 的平台服务费。");
        AnswerTrustEvaluator.Verdict verdict = evaluate("任何情况下退改都免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_CONDITION_EXPANDED);
    }

    @Test
    void arithmeticDerivationIsSupportedOnlyInMultiplierContext() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1",
                "航班延误险按延误 4 小时起赔，每满 4 小时赔付 200 元，单次最高 600 元。");
        AnswerTrustEvaluator.Verdict verdict = evaluate(
                "延误险每满 4 小时赔付 200 元，单次最高 600 元。[1] 延误 8 小时可赔 400 元。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(verdict.claims()).allMatch(claim -> ClaimEdge.SUPPORTED.equals(claim.support()));
    }

    @Test
    void sameAuthorityConflictGoesToManualReview() {
        RetrievedChunk a = chunk("chunk-a", "doc-a", "变更冻结期从每周五 18:00 开始，紧急修复需三方批准。");
        RetrievedChunk b = chunk("chunk-b", "doc-b", "变更冻结期从每周五 20:00 开始，紧急修复需双方批准。");
        AnswerTrustEvaluator.Verdict verdict = evaluate("变更冻结期从每周五 18:00 开始。[1]", List.of(a, b));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.CONFLICT);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_MANUAL_REVIEW);
        assertThat(verdict.claims()).allMatch(claim -> ClaimEdge.FAIL_CONFLICT.equals(claim.failureCode()));
    }

    @Test
    void missingEvidenceAbstains() {
        AnswerTrustEvaluator.Verdict verdict = evaluate("抱歉，当前知识空间中没有找到相关内容。", List.of());
        assertThat(verdict.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_NO_EVIDENCE);
    }

    @Test
    void supersededVersionAbstainsBeforeClaimChecks() {
        org.mockito.Mockito.doReturn(CitationValidation.fail("chunk-1", "ver-old", ClaimEdge.FAIL_VERSION_NOT_CURRENT))
                .when(validator).validateForUser(any(), any(), any());
        RetrievedChunk stale = chunk("chunk-1", "doc-1", "出发前 48 小时以上免收平台服务费。");

        AnswerTrustEvaluator.Verdict verdict = evaluate("出发前 48 小时以上免收平台服务费。[1]", List.of(stale));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_VERSION_SUPERSEDED);
    }

    @Test
    void fakeChunkIdIsError() {
        org.mockito.Mockito.doReturn(CitationValidation.fail("chunk-fake", "ver-fake", ClaimEdge.FAIL_CHUNK_NOT_FOUND))
                .when(validator).validateForUser(any(), any(), any());
        RetrievedChunk fake = chunk("chunk-fake", "doc-1", "出发前 72 小时以上免收平台服务费。");

        AnswerTrustEvaluator.Verdict verdict = evaluate("出发前 72 小时以上免收平台服务费。[1]", List.of(fake));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_INVALID_CITATION);
    }

    @Test
    void generationFailureIsError() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1", "出发前 72 小时以上免收平台服务费。");
        AnswerTrustEvaluator.Verdict verdict = evaluator.evaluate(new AnswerTrustEvaluator.Request(
                "space-1", "user-1", "退改怎么收？", "回答生成失败，请稍后重试。", true, List.of(chunk)), "msg-1");

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_GENERATION_FAILED);
    }

    @Test
    void conditionalClaimAsksForMissingCondition() {
        RetrievedChunk chunk = chunk("chunk-1", "doc-1",
                "航班延误险按延误 4 小时起赔，每满 4 小时赔付 200 元，单次最高 600 元。");
        AnswerTrustEvaluator.Verdict verdict = evaluate("赔付金额取决于实际延误时长。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.CLARIFY);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_MISSING_CONDITION);
    }

    private AnswerTrustEvaluator.Verdict evaluate(String answer, List<RetrievedChunk> chunks) {
        return evaluator.evaluate(new AnswerTrustEvaluator.Request(
                "space-1", "user-1", "问题", answer, false, chunks), "msg-1");
    }

    private static RetrievedChunk chunk(String id, String documentId, String content) {
        Chunk chunk = new Chunk("ver-1", "space-1", documentId, content, 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        return RetrievedChunk.fromDatabase(chunk, 0.6);
    }
}
