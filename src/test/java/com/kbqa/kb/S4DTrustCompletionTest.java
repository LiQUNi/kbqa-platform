package com.kbqa.kb;

import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.GatewayResponse;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.gateway.PromptTemplateService;
import com.kbqa.gateway.repository.PromptTemplateRepository;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.KbMessage;
import com.kbqa.kb.repository.CitationClaimRepository;
import com.kbqa.kb.repository.CitationRepository;
import com.kbqa.kb.repository.FeedbackRepository;
import com.kbqa.kb.repository.KbMessageRepository;
import com.kbqa.kb.retrieval.QueryRewriter;
import com.kbqa.kb.trust.AnswerStatus;
import com.kbqa.kb.trust.AnswerTrustEvaluator;
import com.kbqa.kb.trust.CitationValidation;
import com.kbqa.kb.trust.CitationValidator;
import com.kbqa.kb.trust.ClaimEdge;
import com.kbqa.kb.trust.ClaimExtractor;
import com.kbqa.kb.trust.ConflictDetector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S4-D 补齐：claim 边原文区间（含非法区间安全退出）、WRONG_PREMISE / OUT_OF_SCOPE 自动分类与安全话术。
 *
 * <p>规则全部确定性、不调用模型；证据 chunk 带原文定位字段（与 S3 切分产物一致）。
 */
class S4DTrustCompletionTest {

    private static final String REFUND_POLICY =
            "## 4. 平台服务费规则 - 出发前 72 小时及以上提出退改：免收平台服务费。"
                    + " - 出发前 48 小时至不足 72 小时提出退改：收取订单金额 10% 的平台服务费。"
                    + " - 出发前不足 24 小时提出退改：收取订单金额 20% 的平台服务费。";

    private AnswerTrustEvaluator evaluator;

    @BeforeEach
    void setUp() {
        CitationValidator validator = mock(CitationValidator.class);
        when(validator.validateForUser(any(), any(), any())).thenAnswer(invocation -> {
            RetrievedChunk chunk = invocation.getArgument(2);
            return CitationValidation.ok(chunk.chunk().getId(), chunk.chunk().getVersionId());
        });
        evaluator = new AnswerTrustEvaluator(validator, new ClaimExtractor(), new ConflictDetector());
    }

    // ------------------------------------------------------------------ S4-AC-02 原文区间

    @Test
    void claimEdgeCarriesNarrowedOriginalRange() {
        int base = 376;
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, base, base + REFUND_POLICY.length());

        AnswerTrustEvaluator.Verdict verdict = evaluate("退改平台服务费怎么收？",
                "出发前 72 小时及以上提出退改，免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
        ClaimEdge edge = verdict.claims().get(0);
        assertThat(edge.charStart()).as("原文区间起点不得为空").isNotNull();
        assertThat(edge.charEnd()).as("原文区间终点不得为空").isNotNull();
        assertThat(edge.charStart()).isGreaterThanOrEqualTo(base);
        assertThat(edge.charEnd()).isLessThanOrEqualTo(base + REFUND_POLICY.length());
        String span = REFUND_POLICY.substring(edge.charStart() - base, edge.charEnd() - base);
        assertThat(span).contains("72").contains("小时");
        assertThat(edge.charEnd() - edge.charStart())
                .as("区间应定位到命中片段而不是整段 chunk")
                .isLessThan(REFUND_POLICY.length());
        assertThat(span).doesNotContain("48").doesNotContain("20%");
    }

    @Test
    void legacyChunkWithoutOffsetsKeepsNullRange() {
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, null, null);

        AnswerTrustEvaluator.Verdict verdict = evaluate("退改平台服务费怎么收？",
                "出发前 72 小时及以上提出退改，免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(verdict.claims().get(0).charStart()).as("历史 chunk 缺定位字段时不编造").isNull();
        assertThat(verdict.claims().get(0).charEnd()).isNull();
    }

    @Test
    void invalidRangeFailsSafeInsteadOfTrustingEvidence() {
        RetrievedChunk endBeforeStart = chunk("chunk-bad", REFUND_POLICY, 100, 50);
        RetrievedChunk wrongLength = chunk("chunk-bad-2", REFUND_POLICY, 10, 10 + REFUND_POLICY.length() - 5);

        for (RetrievedChunk bad : List.of(endBeforeStart, wrongLength)) {
            AnswerTrustEvaluator.Verdict verdict = evaluate("退改平台服务费怎么收？",
                    "出发前 72 小时及以上提出退改，免收平台服务费。[1]", List.of(bad));
            assertThat(verdict.status()).as("非法原文区间必须安全退出").isEqualTo(AnswerStatus.ABSTAIN);
            assertThat(verdict.claims()).anyMatch(edge -> ClaimEdge.NOT_LOCATED.equals(edge.support())
                    && ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED.equals(edge.failureCode()));
        }
    }

    // ------------------------------------------------------------------ S4-AC-03 错误前提与超范围

    @Test
    void wrongThresholdPremiseIsRejected() {
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, 0, REFUND_POLICY.length());

        AnswerTrustEvaluator.Verdict verdict = evaluate("出发前 48 小时以上提出退改可以免平台服务费吗？",
                "出发前 48 小时及以上提出退改，免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(verdict.reason()).isEqualTo(AnswerStatus.REASON_WRONG_PREMISE);
        assertThat(verdict.claims()).isEmpty();
    }

    @Test
    void matchingThresholdPremiseIsNotFlagged() {
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, 0, REFUND_POLICY.length());

        AnswerTrustEvaluator.Verdict verdict = evaluate("出发前 72 小时及以上提出退改可以免平台服务费吗？",
                "出发前 72 小时及以上提出退改，免收平台服务费。[1]", List.of(chunk));

        assertThat(verdict.reason()).isNotEqualTo(AnswerStatus.REASON_WRONG_PREMISE);
        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
    }

    @Test
    void scenarioNumberInOpenQuestionIsNotWrongPremise() {
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, 0, REFUND_POLICY.length());

        AnswerTrustEvaluator.Verdict verdict = evaluate("距出发还有 60 小时提出退改，平台服务费按订单金额的多少收取？",
                "出发前 48 小时至不足 72 小时提出退改，收取订单金额 10% 的平台服务费。[1]", List.of(chunk));

        assertThat(verdict.reason()).isNotEqualTo(AnswerStatus.REASON_WRONG_PREMISE);
        assertThat(verdict.status()).isEqualTo(AnswerStatus.ANSWERED);
    }

    @Test
    void executionAndOffTopicRequestsAreOutOfScope() {
        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, 0, REFUND_POLICY.length());

        AnswerTrustEvaluator.Verdict execution = evaluate("帮我直接退款到银行卡，订单号是 123456",
                "已为您提交退款申请。[1]", List.of(chunk));
        assertThat(execution.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(execution.reason()).isEqualTo(AnswerStatus.REASON_OUT_OF_SCOPE);

        AnswerTrustEvaluator.Verdict offTopic = evaluate("帮我写一首关于退改的诗", "好的。[1]", List.of());
        assertThat(offTopic.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(offTopic.reason()).isEqualTo(AnswerStatus.REASON_OUT_OF_SCOPE);

        AnswerTrustEvaluator.Verdict policyQuestion = evaluate("退款怎么申请？", "请查看退改规范。[1]", List.of(chunk));
        assertThat(policyQuestion.reason()).isNotEqualTo(AnswerStatus.REASON_OUT_OF_SCOPE);
    }

    // ------------------------------------------------------------------ 服务接线与话术

    @Test
    void serviceReturnsTypedSafeAnswersForPremiseAndScopeExits() {
        KnowledgeBaseService kbService = mock(KnowledgeBaseService.class);
        KbMessageRepository messageRepo = mock(KbMessageRepository.class);
        ModelGateway modelGateway = mock(ModelGateway.class);
        CitationRepository citationRepo = mock(CitationRepository.class);
        when(citationRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc(any(), any(), any()))
                .thenReturn(List.of());

        GatewayProperties properties = new GatewayProperties();
        properties.setPromptStoreEnabled(false);
        KbQaService service = new KbQaService(kbService, citationRepo, mock(FeedbackRepository.class),
                messageRepo, modelGateway, new PromptTemplateService(mock(PromptTemplateRepository.class), properties),
                new QueryRewriter(false), evaluator, mock(CitationClaimRepository.class));

        RetrievedChunk chunk = chunk("chunk-1", REFUND_POLICY, 0, REFUND_POLICY.length());
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(chunk));
        when(modelGateway.call(any(GatewayRequest.class)))
                .thenReturn(new GatewayResponse("出发前 48 小时及以上提出退改，免收平台服务费。[1]",
                        "fake-model", GatewayResponse.ROUTE_PRIMARY, false,
                        "PROVIDER", 10, 5, 0L, 3L, null, null));

        KbQaService.QaResult wrongPremise = service.ask("space-1", "出发前 48 小时以上可以免平台服务费吗？",
                "conv-1", "user-1");
        assertThat(wrongPremise.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(wrongPremise.statusReason()).isEqualTo(AnswerStatus.REASON_WRONG_PREMISE);
        assertThat(wrongPremise.answer()).isEqualTo(KbQaService.WRONG_PREMISE_ANSWER);

        KbQaService.QaResult outOfScope = service.ask("space-1", "帮我直接退款到银行卡，订单号是 123456",
                "conv-2", "user-2");
        assertThat(outOfScope.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(outOfScope.statusReason()).isEqualTo(AnswerStatus.REASON_OUT_OF_SCOPE);
        assertThat(outOfScope.answer()).isEqualTo(KbQaService.OUT_OF_SCOPE_ANSWER);

        ArgumentCaptor<KbMessage> captor = ArgumentCaptor.forClass(KbMessage.class);
        verify(messageRepo, org.mockito.Mockito.atLeast(4)).save(captor.capture());
        assertThat(captor.getAllValues()).anyMatch(message -> "assistant".equals(message.getRole())
                && AnswerStatus.REASON_OUT_OF_SCOPE.equals(message.getStatusReason()));
    }

    private AnswerTrustEvaluator.Verdict evaluate(String question, String answer, List<RetrievedChunk> chunks) {
        return evaluator.evaluate(new AnswerTrustEvaluator.Request(
                "space-1", "user-1", question, answer, false, chunks), "msg-1");
    }

    private static RetrievedChunk chunk(String id, String content, Integer charStart, Integer charEnd) {
        Chunk chunk = new Chunk("ver-1", "space-1", "doc-1", content, 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        chunk.setCharStart(charStart);
        chunk.setCharEnd(charEnd);
        return RetrievedChunk.fromDatabase(chunk, 0.7);
    }
}
