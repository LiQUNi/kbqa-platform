package com.kbqa.kb;

import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.GatewayResponse;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.gateway.PromptTemplateService;
import com.kbqa.gateway.repository.PromptTemplateRepository;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Citation;
import com.kbqa.kb.entity.KbMessage;
import com.kbqa.kb.repository.CitationClaimRepository;
import com.kbqa.kb.repository.CitationRepository;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.FeedbackRepository;
import com.kbqa.kb.repository.KbMessageRepository;
import com.kbqa.kb.retrieval.QueryRewriter;
import com.kbqa.kb.trust.AnswerStatus;
import com.kbqa.kb.trust.AnswerTrustEvaluator;
import com.kbqa.kb.trust.ClaimExtractor;
import com.kbqa.kb.trust.ConflictDetector;
import com.kbqa.kb.trust.CitationValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * S4-AC-06 端到端故障安全：真实校验器 + 服务编排（只有网关/仓储被内存替身替代）。
 *
 * <p>空答、网关超时、伪造引用、版本被替代都必须显式失败；旧客户端字段（messageId/answer/citations/
 * confidence/conversationId）始终存在，不需改调用方即可继续工作。
 */
class S4EndToEndFaultTest {

    private KnowledgeBaseService kbService;
    private ChunkRepository chunkRepo;
    private ChunkEligibility eligibility;
    private PermissionService permissions;
    private ModelGateway modelGateway;
    private CitationRepository citationRepo;
    private KbMessageRepository messageRepo;
    private KbQaService service;

    @BeforeEach
    void setUp() {
        kbService = mock(KnowledgeBaseService.class);
        chunkRepo = mock(ChunkRepository.class);
        eligibility = mock(ChunkEligibility.class);
        permissions = mock(PermissionService.class);
        modelGateway = mock(ModelGateway.class);
        citationRepo = mock(CitationRepository.class);
        messageRepo = mock(KbMessageRepository.class);
        when(citationRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc(any(), any(), any()))
                .thenReturn(List.of());
        when(permissions.canRead(any(), any())).thenReturn(true);
        when(eligibility.isCurrent(any(), any())).thenReturn(true);

        GatewayProperties properties = new GatewayProperties();
        properties.setPromptStoreEnabled(false);
        service = new KbQaService(kbService, citationRepo, mock(FeedbackRepository.class), messageRepo,
                modelGateway, new PromptTemplateService(mock(PromptTemplateRepository.class), properties),
                new QueryRewriter(false),
                new AnswerTrustEvaluator(new CitationValidator(chunkRepo, eligibility, permissions),
                        new ClaimExtractor(), new ConflictDetector()),
                mock(CitationClaimRepository.class));
    }

    @Test
    void blankAnswerIsExplicitError() {
        RetrievedChunk retrieved = givenChunk("chunk-1", "ver-1", "出发前 72 小时以上免收平台服务费。");
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response("   "));

        KbQaService.QaResult result = service.ask("space-1", "退改怎么收？", "conv-1", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_GENERATION_FAILED);
        assertLegacyFields(result);
        assertThat(result.citations()).hasSize(1);
        assertThat(result.citations().get(0).getValidation()).isEqualTo("PASS");
    }

    @Test
    void gatewayTimeoutIsExplicitError() {
        givenChunk("chunk-1", "ver-1", "出发前 72 小时以上免收平台服务费。");
        when(modelGateway.call(any(GatewayRequest.class))).thenThrow(new RuntimeException("timeout"));

        KbQaService.QaResult result = service.ask("space-1", "退改怎么收？", "conv-2", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(result.answer()).contains("回答生成失败");
        assertLegacyFields(result);
    }

    @Test
    void forgedCitationIsRejectedAndNotReturnedAsVerified() {
        // 检索返回的 chunk 在库里不存在：模拟伪造/已删除 ChunkID
        Chunk forged = chunk("chunk-fake", "ver-1", "出发前 72 小时以上免收平台服务费。");
        when(chunkRepo.findById("chunk-fake")).thenReturn(Optional.empty());
        when(kbService.retrieve(any(), any(), anyInt()))
                .thenReturn(List.of(RetrievedChunk.fromDatabase(forged, 0.9)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response("出发前 72 小时以上免收平台服务费。[1]"));

        KbQaService.QaResult result = service.ask("space-1", "退改怎么收？", "conv-3", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_INVALID_CITATION);
        assertThat(result.citations()).as("失败引用不进入已验证列表").isEmpty();
        assertThat(result.answer()).doesNotContain("免收").contains("未通过引用校验");
        assertLegacyFields(result);
    }

    @Test
    void supersededVersionIsAbstainAndAnsweredCaseKeepsOldContract() {
        Chunk stale = chunk("chunk-old", "ver-old", "旧版：出发前 48 小时以上免收平台服务费。");
        when(chunkRepo.findById("chunk-old")).thenReturn(Optional.of(stale));
        when(eligibility.isCurrent(any(), any())).thenReturn(false);
        when(kbService.retrieve(any(), any(), anyInt()))
                .thenReturn(List.of(RetrievedChunk.fromDatabase(stale, 0.8)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response("出发前 48 小时以上免收平台服务费。[1]"));

        KbQaService.QaResult staleResult = service.ask("space-1", "免服务费时限？", "conv-4", "user-1");
        assertThat(staleResult.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(staleResult.statusReason()).isEqualTo(AnswerStatus.REASON_VERSION_SUPERSEDED);
        assertThat(staleResult.citations()).isEmpty();
        assertLegacyFields(staleResult);

        RetrievedChunk fresh = givenChunk("chunk-new", "ver-2", "出发前 72 小时以上免收平台服务费。");
        when(eligibility.isCurrent(any(), any())).thenReturn(true);
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response("出发前 72 小时以上免收平台服务费。[1]"));
        KbQaService.QaResult ok = service.ask("space-1", "免服务费时限？", "conv-5", "user-1");
        assertThat(ok.status()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(ok.citations()).hasSize(1);
        assertThat(ok.claims()).isNotEmpty();
        assertLegacyFields(ok);
        assertThat(fresh.chunk().getId()).isEqualTo("chunk-new");
    }

    @Test
    void gatewayDegradedAnswerIsExplicitErrorAndExcludedFromHistory() {
        // D-1：全模型失败时网关不抛异常而是返回兜底话术，状态必须是 ERROR/GENERATION_FAILED
        givenChunk("chunk-1", "ver-1", "出发前 72 小时以上免收平台服务费。");
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(GatewayResponse.degraded(
                "当前模型服务繁忙，请稍后重试。", null, null, 2L));

        KbQaService.QaResult result = service.ask("space-1", "退改怎么收？", "conv-degraded", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_GENERATION_FAILED);
        assertThat(result.answer()).contains("请稍后重试").doesNotContain("免收");
        assertLegacyFields(result);

        // 下一轮对话：上一轮的降级话术（ERROR 状态）不得进入 Prompt 历史
        KbMessage degraded = new KbMessage("space-1", "conv-history", "msg-degraded", "user-1",
                "assistant", result.answer(), "low", 0.5);
        degraded.setAnswerStatus(AnswerStatus.ERROR);
        degraded.setStatusReason(AnswerStatus.REASON_GENERATION_FAILED);
        when(messageRepo.findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc("space-1", "conv-history", "user-1"))
                .thenReturn(List.of(degraded));
        when(modelGateway.call(any(GatewayRequest.class)))
                .thenReturn(response("出发前 72 小时以上免收平台服务费。[1]"));

        service.ask("space-1", "退改怎么收？", "conv-history", "user-1");

        ArgumentCaptor<GatewayRequest> captor = ArgumentCaptor.forClass(GatewayRequest.class);
        verify(modelGateway, atLeast(2)).call(captor.capture());
        assertThat(captor.getValue().userPrompt()).doesNotContain("请稍后重试");
    }

    private RetrievedChunk givenChunk(String id, String versionId, String content) {
        Chunk chunk = chunk(id, versionId, content);
        when(chunkRepo.findById(id)).thenReturn(Optional.of(chunk));
        when(kbService.retrieve(any(), any(), anyInt()))
                .thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.8)));
        return RetrievedChunk.fromDatabase(chunk, 0.8);
    }

    private static void assertLegacyFields(KbQaService.QaResult result) {
        assertThat(result.messageId()).isNotBlank();
        assertThat(result.answer()).isNotBlank();
        assertThat(result.citations()).isNotNull();
        assertThat(result.confidence()).isNotNull();
        assertThat(result.conversationId()).isNotBlank();
        List<String> fields = java.util.Arrays.stream(KbQaService.QaResult.class.getRecordComponents())
                .map(component -> component.getName()).toList();
        assertThat(fields).contains("messageId", "answer", "citations", "confidence", "conversationId");
    }

    private static Chunk chunk(String id, String versionId, String content) {
        Chunk chunk = new Chunk(versionId, "space-1", "doc-1", content, 0);
        org.springframework.test.util.ReflectionTestUtils.setField(chunk, "id", id);
        return chunk;
    }

    private static GatewayResponse response(String content) {
        return new GatewayResponse(content, "fake-model", GatewayResponse.ROUTE_PRIMARY, false,
                "PROVIDER", 10, 5, 0L, 3L, null, null);
    }
}
