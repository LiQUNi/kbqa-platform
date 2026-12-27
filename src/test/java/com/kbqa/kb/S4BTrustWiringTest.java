package com.kbqa.kb;

import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.GatewayResponse;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.gateway.PromptTemplateService;
import com.kbqa.gateway.repository.PromptTemplateRepository;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Citation;
import com.kbqa.kb.entity.CitationClaim;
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
import static org.mockito.Mockito.*;

/**
 * S4-B 接线：状态写入消息、claim 边落库、引用带校验结果，且旧字段（messageId/answer/citations）不变。
 */
class S4BTrustWiringTest {

    private KnowledgeBaseService kbService;
    private CitationRepository citationRepo;
    private KbMessageRepository messageRepo;
    private CitationClaimRepository claimRepo;
    private ModelGateway modelGateway;
    private CitationValidator validator;
    private KbQaService service;

    @BeforeEach
    void setUp() {
        kbService = mock(KnowledgeBaseService.class);
        citationRepo = mock(CitationRepository.class);
        messageRepo = mock(KbMessageRepository.class);
        claimRepo = mock(CitationClaimRepository.class);
        modelGateway = mock(ModelGateway.class);
        validator = mock(CitationValidator.class);

        when(citationRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(claimRepo.saveAll(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.existsByConversationIdAndSpaceIdNot(any(), any())).thenReturn(false);
        when(messageRepo.existsByConversationIdAndUserIdNot(any(), any())).thenReturn(false);
        when(messageRepo.findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc(any(), any(), any()))
                .thenReturn(List.of());

        GatewayProperties properties = new GatewayProperties();
        properties.setPromptStoreEnabled(false);
        service = new KbQaService(kbService, citationRepo, mock(FeedbackRepository.class), messageRepo,
                modelGateway, new PromptTemplateService(mock(PromptTemplateRepository.class), properties),
                new QueryRewriter(false),
                new AnswerTrustEvaluator(validator, new ClaimExtractor(), new ConflictDetector()),
                claimRepo);
    }

    @Test
    void answeredAnswerPersistsClaimEdgesAndStatus() {
        Chunk chunk = chunk("chunk-1", "出发前 72 小时及以上提出退改：免收平台服务费。");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.8)));
        when(modelGateway.call(any(GatewayRequest.class)))
                .thenReturn(response("出发前 72 小时及以上提出退改，免收平台服务费。[1]"));
        when(validator.validateForUser(any(), any(), any()))
                .thenReturn(CitationValidation.ok("chunk-1", "ver-1"));

        KbQaService.QaResult result = service.ask("space-1", "退改服务费怎么收？", "conv-1", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(result.messageId()).isNotBlank();
        assertThat(result.citations()).hasSize(1);
        Citation citation = result.citations().get(0);
        assertThat(citation.getValidation()).isEqualTo("PASS");
        assertThat(citation.getMessageId()).isEqualTo(result.messageId());

        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<CitationClaim>> claims = ArgumentCaptor.forClass(List.class);
        verify(claimRepo).saveAll(claims.capture());
        assertThat(claims.getValue()).hasSize(1);
        CitationClaim claim = claims.getValue().get(0);
        assertThat(claim.getMessageId()).isEqualTo(result.messageId());
        assertThat(claim.getSupport()).isEqualTo("SUPPORTED");
        assertThat(claim.getChunkId()).isEqualTo("chunk-1");
        assertThat(claim.getVersionId()).isEqualTo("ver-1");

        ArgumentCaptor<KbMessage> message = ArgumentCaptor.forClass(KbMessage.class);
        verify(messageRepo, times(2)).save(message.capture());
        KbMessage assistant = message.getAllValues().stream()
                .filter(item -> "assistant".equals(item.getRole()))
                .findFirst().orElseThrow();
        assertThat(assistant.getAnswerStatus()).isEqualTo(AnswerStatus.ANSWERED);
        assertThat(assistant.getStatusReason()).isNull();
    }

    @Test
    void noEvidencePersistsAbstainStatusWithOldFieldsIntact() {
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of());

        KbQaService.QaResult result = service.ask("space-1", "宠物能入住吗？", "conv-2", "user-1");

        assertThat(result.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_NO_EVIDENCE);
        assertThat(result.claims()).isEmpty();
        assertThat(result.citations()).isEmpty();
        assertThat(result.messageId()).isNotBlank();
        assertThat(result.answer()).contains("没有找到");
        ArgumentCaptor<KbMessage> message = ArgumentCaptor.forClass(KbMessage.class);
        verify(messageRepo, times(2)).save(message.capture());
        KbMessage assistant = message.getAllValues().stream()
                .filter(item -> "assistant".equals(item.getRole()))
                .findFirst().orElseThrow();
        assertThat(assistant.getAnswerStatus()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(assistant.getStatusReason()).isEqualTo(AnswerStatus.REASON_NO_EVIDENCE);
    }

    private static Chunk chunk(String id, String content) {
        Chunk chunk = new Chunk("ver-1", "space-1", "doc-1", content, 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        return chunk;
    }

    private static GatewayResponse response(String content) {
        return new GatewayResponse(content, "fake-model", GatewayResponse.ROUTE_PRIMARY, false,
                "PROVIDER", 10, 5, 0L, 3L, null, null);
    }
}
