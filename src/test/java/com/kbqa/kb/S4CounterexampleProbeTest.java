package com.kbqa.kb;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.GatewayRequest;
import com.kbqa.gateway.GatewayResponse;
import com.kbqa.gateway.ModelGateway;
import com.kbqa.gateway.PromptTemplateService;
import com.kbqa.gateway.repository.PromptTemplateRepository;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Citation;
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
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

/**
 * S4 反例翻转验证：S4-A 记录的四个改造前缺陷，在 S4-B 之后必须被安全输出拦住。
 *
 * <p>覆盖：真引用假结论 → ABSTAIN；生成失败 → ERROR（不再是“成功形态”）；
 * 旧版本引用 → ABSTAIN(VERSION_SUPERSEDED) 且不进入已验证引用；QaResult 有机器可判状态。
 *
 * <p>改造前证据保留在 evidence/s4-a/counterexamples-before.json；本类只断言修复后的行为。
 */
class S4CounterexampleProbeTest {

    private static final List<Map<String, Object>> OBSERVATIONS = new ArrayList<>();

    private KnowledgeBaseService kbService;
    private CitationRepository citationRepo;
    private KbMessageRepository messageRepo;
    private CitationClaimRepository claimRepo;
    private ModelGateway modelGateway;
    private CitationValidator validator;
    private List<Citation> savedCitations;

    @BeforeEach
    void setUp() {
        kbService = mock(KnowledgeBaseService.class);
        citationRepo = mock(CitationRepository.class);
        FeedbackRepository feedbackRepo = mock(FeedbackRepository.class);
        messageRepo = mock(KbMessageRepository.class);
        claimRepo = mock(CitationClaimRepository.class);
        modelGateway = mock(ModelGateway.class);
        validator = mock(CitationValidator.class);
        savedCitations = new ArrayList<>();

        when(citationRepo.save(any())).thenAnswer(inv -> {
            Citation citation = inv.getArgument(0);
            savedCitations.add(citation);
            return citation;
        });
        when(feedbackRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(messageRepo.existsByConversationIdAndSpaceIdNot(any(), any())).thenReturn(false);
        when(messageRepo.existsByConversationIdAndUserIdNot(any(), any())).thenReturn(false);
        when(messageRepo.findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc(any(), any(), any()))
                .thenReturn(List.of());
    }

    @AfterAll
    static void writeEvidence() throws Exception {
        String dir = System.getProperty("s4.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s4-counterexamples-after");
        payload.put("revision", System.getProperty("s4.revision", "unknown"));
        payload.put("observations", OBSERVATIONS);
        Files.writeString(path.resolve("counterexamples-after.json"),
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(payload),
                StandardCharsets.UTF_8);
    }

    @Test
    void unsupportedClaimBecomesAbstainInsteadOfNormalAnswer() {
        Chunk chunk = chunk("ver-active", "无法安排时全额退款，并额外补偿首晚房费的 100%。", "chunk-1");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.8)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response(
                "到店无房时全额退款，补偿首晚房费 100%，并另行赔付全部住宿费。[1]"));
        when(validator.validateForUser(any(), any(), any()))
                .thenReturn(CitationValidation.ok("chunk-1", "ver-active"));

        KbQaService.QaResult result = service().ask("space-1", "到店无房怎么处理？", "conv-1", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "unsupported-claim");
        row.put("status", result.status());
        row.put("reason", result.statusReason());
        row.put("claims", result.claims().stream().map(ClaimEdge::support).toList());
        OBSERVATIONS.add(row);

        assertThat(result.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_UNSUPPORTED_CLAIM);
        assertThat(result.claims()).anyMatch(claim -> ClaimEdge.UNSUPPORTED.equals(claim.support()));
    }

    @Test
    void modelFailureIsMarkedErrorNotSuccessfulAnswer() {
        Chunk chunk = chunk("ver-active", "出发前 72 小时以上退改免收平台服务费。", "chunk-2");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.75)));
        when(modelGateway.call(any(GatewayRequest.class))).thenThrow(new IllegalStateException("synthetic gateway down"));
        when(validator.validateForUser(any(), any(), any()))
                .thenReturn(CitationValidation.ok("chunk-2", "ver-active"));

        KbQaService.QaResult result = service().ask("space-1", "退改服务费怎么收？", "conv-2", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "model-failure");
        row.put("status", result.status());
        row.put("reason", result.statusReason());
        OBSERVATIONS.add(row);

        assertThat(result.status()).isEqualTo(AnswerStatus.ERROR);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_GENERATION_FAILED);
        assertThat(result.answer()).startsWith("回答生成失败");
    }

    @Test
    void staleVersionCitationIsRejectedFromVerifiedAnswer() {
        Chunk stale = chunk("ver-old", "旧版规范：出发前 48 小时以上免平台服务费。", "chunk-3");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(stale, 0.7)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response(
                "出发前 48 小时以上免收平台服务费。[1]"));
        when(validator.validateForUser(any(), any(), any())).thenReturn(CitationValidation.fail(
                "chunk-3", "ver-old", ClaimEdge.FAIL_VERSION_NOT_CURRENT));

        KbQaService.QaResult result = service().ask("space-1", "免服务费时限是多少？", "conv-3", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "stale-version");
        row.put("status", result.status());
        row.put("reason", result.statusReason());
        row.put("verifiedCitations", result.citations().size());
        row.put("persistedValidation", savedCitations.stream().map(Citation::getValidation).toList());
        OBSERVATIONS.add(row);

        assertThat(result.status()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(result.statusReason()).isEqualTo(AnswerStatus.REASON_VERSION_SUPERSEDED);
        assertThat(result.citations()).as("旧版本引用不能作为已验证依据返回").isEmpty();
        assertThat(savedCitations).hasSize(1);
        assertThat(savedCitations.get(0).getValidation()).isEqualTo("FAIL");
        assertThat(savedCitations.get(0).getFailureCode()).isEqualTo(ClaimEdge.FAIL_VERSION_NOT_CURRENT);
    }

    @Test
    void qaResultExposesStatusContract() {
        List<String> fields = fieldsOf();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "status-contract");
        row.put("resultFields", fields);
        OBSERVATIONS.add(row);
        assertThat(fields).contains("status", "statusReason", "claims");
    }

    private KbQaService service() {
        GatewayProperties properties = new GatewayProperties();
        properties.setPromptStoreEnabled(false);
        AnswerTrustEvaluator evaluator = new AnswerTrustEvaluator(validator, new ClaimExtractor(),
                new ConflictDetector());
        return new KbQaService(kbService, citationRepo, mock(FeedbackRepository.class), messageRepo,
                modelGateway, new PromptTemplateService(mock(PromptTemplateRepository.class), properties),
                new QueryRewriter(false), evaluator, claimRepo);
    }

    private static List<String> fieldsOf() {
        return Arrays.stream(KbQaService.QaResult.class.getRecordComponents())
                .map(rc -> rc.getName())
                .collect(Collectors.toList());
    }

    private static Chunk chunk(String versionId, String content, String id) {
        Chunk chunk = new Chunk(versionId, "space-1", "doc-1", content, 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        return chunk;
    }

    private static GatewayResponse response(String content) {
        return new GatewayResponse(content, "fake-model", GatewayResponse.ROUTE_PRIMARY, false,
                "PROVIDER", 10, 5, 0L, 3L, null, null);
    }
}
