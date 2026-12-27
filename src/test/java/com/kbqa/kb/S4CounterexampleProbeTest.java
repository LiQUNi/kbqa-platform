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
import com.kbqa.kb.repository.CitationRepository;
import com.kbqa.kb.repository.FeedbackRepository;
import com.kbqa.kb.repository.KbMessageRepository;
import com.kbqa.kb.retrieval.QueryRewriter;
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
 * S4-A 失败反例探针：记录 S4-B 之前的真实行为，不修产品代码。
 *
 * <p>四个反例（对应 D-05 的四类断言）：
 * <ol>
 *   <li>“真引用但假结论”：答案多出证据未支持的事实，引用照样落库；</li>
 *   <li>模型失败仍返回成功形态：回答文本是失败话术，但引用与 confidence 照常写入（KI-08）；</li>
 *   <li>引用不校验版本当前性：检索结果里带旧 versionId 的 chunk 直接成为引用；</li>
 *   <li>输出没有机器可判状态：{@code QaResult} 只有 messageId/answer/citations/confidence。</li>
 * </ol>
 *
 * <p>本类断言的是“改造前行为”。S4-B 接入校验后，这里改为断言修复后的行为，
 * 修复前证据保留在 evidence/s4-a/counterexamples-before.json（{@code -Ds4.evidence} 指定目录）。
 */
class S4CounterexampleProbeTest {

    private static final List<Map<String, Object>> OBSERVATIONS = new ArrayList<>();

    private KbQaService qaService;
    private KnowledgeBaseService kbService;
    private CitationRepository citationRepo;
    private ModelGateway modelGateway;
    private List<Citation> savedCitations;

    @BeforeEach
    void setUp() {
        kbService = mock(KnowledgeBaseService.class);
        citationRepo = mock(CitationRepository.class);
        FeedbackRepository feedbackRepo = mock(FeedbackRepository.class);
        KbMessageRepository messageRepo = mock(KbMessageRepository.class);
        modelGateway = mock(ModelGateway.class);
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

        GatewayProperties properties = new GatewayProperties();
        properties.setPromptStoreEnabled(false);
        qaService = new KbQaService(kbService, citationRepo, feedbackRepo,
                messageRepo, modelGateway,
                new PromptTemplateService(mock(PromptTemplateRepository.class), properties),
                new QueryRewriter(false));
    }

    @AfterAll
    static void writeEvidence() throws Exception {
        String dir = System.getProperty("s4.evidence");
        if (dir == null) return;
        Path path = Path.of(dir);
        Files.createDirectories(path);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("kind", "s4-counterexamples-before");
        payload.put("revision", System.getProperty("s4.revision", "unknown"));
        payload.put("observations", OBSERVATIONS);
        Files.writeString(path.resolve("counterexamples-before.json"),
                new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsString(payload),
                StandardCharsets.UTF_8);
    }

    @Test
    void unsupportedClaimStillGetsCitationsAndNoStatus() {
        Chunk chunk = chunk("ver-active", "无法安排时全额退款，并额外补偿首晚房费的 100%。", "chunk-1");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.8)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response(
                "到店无房时全额退款，补偿首晚房费 100%，并另行赔付全部住宿费。[1]"));

        KbQaService.QaResult result = qaService.ask("space-1", "到店无房怎么处理？", "conv-1", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "unsupported-claim");
        row.put("answer", result.answer());
        row.put("citationCount", savedCitations.size());
        row.put("confidence", result.confidence());
        row.put("resultFields", fieldsOf(result));
        row.put("claimLevelValidation", false);
        OBSERVATIONS.add(row);

        assertThat(savedCitations).as("改造前：引用照常落库，未按 claim 支持性过滤").hasSize(1);
        assertThat(result.confidence()).isNotNull();
        assertThat(fieldsOf(result)).as("改造前：无 status/statusReason/claims 字段")
                .doesNotContain("status", "statusReason", "claims");
    }

    @Test
    void modelFailureStillLooksLikeSuccessfulAnswer() {
        Chunk chunk = chunk("ver-active", "出发前 72 小时以上退改免收平台服务费。", "chunk-2");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(chunk, 0.75)));
        when(modelGateway.call(any(GatewayRequest.class))).thenThrow(new IllegalStateException("synthetic gateway down"));

        KbQaService.QaResult result = qaService.ask("space-1", "退改服务费怎么收？", "conv-2", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "model-failure");
        row.put("answer", result.answer());
        row.put("citationCount", savedCitations.size());
        row.put("confidence", result.confidence());
        row.put("machineReadableStatus", false);
        OBSERVATIONS.add(row);

        assertThat(result.answer()).startsWith("回答生成失败");
        assertThat(savedCitations).as("改造前：生成失败也写入引用").isNotEmpty();
        assertThat(result.confidence()).as("改造前：失败仍给出 confidence").isNotNull();
    }

    @Test
    void staleVersionChunkBecomesCitationWithoutRecheck() {
        Chunk stale = chunk("ver-old", "旧版规范：出发前 48 小时以上免平台服务费。", "chunk-3");
        when(kbService.retrieve(any(), any(), anyInt())).thenReturn(List.of(RetrievedChunk.fromDatabase(stale, 0.7)));
        when(modelGateway.call(any(GatewayRequest.class))).thenReturn(response(
                "出发前 48 小时以上免收平台服务费。[1]"));

        qaService.ask("space-1", "免服务费时限是多少？", "conv-3", "user-1");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "stale-version");
        row.put("citedVersionIds", savedCitations.stream().map(Citation::getVersionId).distinct().toList());
        row.put("versionRevalidatedAfterRetrieval", false);
        OBSERVATIONS.add(row);

        assertThat(savedCitations).hasSize(1);
        assertThat(savedCitations.get(0).getVersionId()).as("改造前：旧版本 chunk 直接成为引用").isEqualTo("ver-old");
    }

    @Test
    void qaResultHasNoAnswerStatusContract() {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("case", "missing-status-contract");
        row.put("resultFields", fieldsOf(null));
        OBSERVATIONS.add(row);
        assertThat(fieldsOf(null)).doesNotContain("status", "claims");
    }

    private static List<String> fieldsOf(KbQaService.QaResult ignored) {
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
