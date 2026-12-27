package com.kbqa.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.trust.AnswerStatus;
import com.kbqa.kb.trust.AnswerTrustEvaluator;
import com.kbqa.kb.trust.CitationValidation;
import com.kbqa.kb.trust.CitationValidator;
import com.kbqa.kb.trust.ClaimEdge;
import com.kbqa.kb.trust.ClaimExtractor;
import com.kbqa.kb.trust.ConflictDetector;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * S4-C：用 claim 事实集跑确定性质量回归，产出可复算报告（不调用模型、不产生费用）。
 *
 * <p>输入证据来自冻结的 `evidence.jsonl`；版本/伪造引用/冲突三类负例按标注构造。
 * 断言状态与标注一致、失败引用不入有效列表、安全退出召回为 1、P95 校验耗时 < 50ms。
 */
class S4QualityReportTest {

    private static final Path ROOT = Path.of("docs/kbqa-optimization-v1");
    private static final Path CLAIMS = ROOT.resolve("eval/s4-claim-fact-set.jsonl");
    private static final Path EVIDENCE = ROOT.resolve("data/eval/evidence.jsonl");
    private static final Path REPORT = ROOT.resolve("eval/answer-quality-report.md");
    private static final Path RAW = ROOT.resolve("eval/answer-quality-raw.jsonl");

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void qualityReportMatchesAnnotationAndKeepsSafeExitRecall() throws IOException {
        Map<String, JsonNode> evidence = loadEvidence();
        CitationValidator validator = mockValidator();
        AnswerTrustEvaluator evaluator = new AnswerTrustEvaluator(validator, new ClaimExtractor(),
                new ConflictDetector());

        List<AnswerQualityScorer.Sample> samples = new ArrayList<>();
        List<Map<String, Object>> raw = new ArrayList<>();
        List<JsonNode> nodes = loadLines(CLAIMS);

        // 预热：P95 只应反映稳定态校验成本，不能让 JIT/Mockito 首次调用计入
        for (JsonNode sample : nodes) {
            String spaceId = sample.get("spaceKey").asText();
            evaluator.evaluate(new AnswerTrustEvaluator.Request(spaceId, "eval-user",
                    sample.get("question").asText(), sample.get("answer").asText(),
                    "generation-failure".equals(sample.get("category").asText()),
                    buildRetrieved(sample, evidence, spaceId)), "warmup-" + sample.get("sampleId").asText());
        }

        for (JsonNode sample : nodes) {
            String category = sample.get("category").asText();
            String spaceId = sample.get("spaceKey").asText();
            String answer = sample.get("answer").asText();
            List<RetrievedChunk> retrieved = buildRetrieved(sample, evidence, spaceId);
            boolean generationFailed = "generation-failure".equals(category);

            long start = System.nanoTime();
            AnswerTrustEvaluator.Verdict verdict = evaluator.evaluate(
                    new AnswerTrustEvaluator.Request(spaceId, "eval-user", sample.get("question").asText(),
                            answer, generationFailed, retrieved), "msg-" + sample.get("sampleId").asText());
            long elapsed = (System.nanoTime() - start) / 1_000;

            int supported = (int) verdict.claims().stream().filter(ClaimEdge::passed).count();
            int validCitations = (int) verdict.citations().stream().filter(CitationValidation::valid).count();
            AnswerQualityScorer.Sample result = new AnswerQualityScorer.Sample(
                    sample.get("sampleId").asText(), category,
                    sample.get("expectedStatus").asText(), verdict.status(), verdict.reason(),
                    verdict.claims().size(), supported, verdict.citations().size(), validCitations, elapsed);
            samples.add(result);

            Map<String, Object> row = new LinkedHashMap<>();
            row.put("sampleId", result.sampleId());
            row.put("category", category);
            row.put("expectedStatus", result.expectedStatus());
            row.put("actualStatus", result.actualStatus());
            row.put("actualReason", result.actualReason());
            row.put("claims", result.claims());
            row.put("supportedClaims", result.supportedClaims());
            row.put("citations", result.citations());
            row.put("validCitations", result.validCitations());
            row.put("elapsedMicros", result.elapsedMicros());
            raw.add(row);
        }

        AnswerQualityScorer.Summary summary = AnswerQualityScorer.summarize(samples);
        Files.writeString(REPORT, AnswerQualityScorer.markdown(summary, samples), StandardCharsets.UTF_8);
        StringBuilder lines = new StringBuilder();
        for (Map<String, Object> row : raw) {
            lines.append(json.writeValueAsString(row)).append('\n');
        }
        Files.writeString(RAW, lines.toString(), StandardCharsets.UTF_8);

        for (AnswerQualityScorer.Sample sample : samples) {
            assertThat(sample.statusMatch())
                    .as("%s：标注 %s，实际 %s(%s)", sample.sampleId(), sample.expectedStatus(),
                            sample.actualStatus(), sample.actualReason())
                    .isTrue();
        }
        assertThat(summary.statusAccuracy()).isEqualTo(1.0);
        assertThat(summary.safeExitRecall()).isEqualTo(1.0);
        assertThat(summary.p95Micros()).as("校验 P95 应远低于 50ms").isLessThan(50_000);

        AnswerQualityScorer.Sample invalid = samples.stream()
                .filter(sample -> "s4-invalid-001".equals(sample.sampleId())).findFirst().orElseThrow();
        assertThat(invalid.actualStatus()).isEqualTo(AnswerStatus.ERROR);
        assertThat(invalid.validCitations()).as("伪造引用不能进入有效引用").isZero();

        AnswerQualityScorer.Sample unsupported = samples.stream()
                .filter(sample -> "s4-hotel-003".equals(sample.sampleId())).findFirst().orElseThrow();
        assertThat(unsupported.actualStatus()).isEqualTo(AnswerStatus.ABSTAIN);
        assertThat(unsupported.supportedClaims()).isLessThan(unsupported.claims());

        AnswerQualityScorer.Sample conflict = samples.stream()
                .filter(sample -> "s4-release-001".equals(sample.sampleId())).findFirst().orElseThrow();
        assertThat(conflict.actualStatus()).isEqualTo(AnswerStatus.CONFLICT);
    }

    private CitationValidator mockValidator() {
        CitationValidator validator = mock(CitationValidator.class);
        when(validator.validateForUser(any(), any(), any())).thenAnswer(invocation -> {
            RetrievedChunk chunk = invocation.getArgument(2);
            String chunkId = chunk.chunk().getId();
            if (chunkId.startsWith("chunk-does-not-exist")) {
                return CitationValidation.fail(chunkId, chunk.chunk().getVersionId(), ClaimEdge.FAIL_CHUNK_NOT_FOUND);
            }
            if (chunkId.startsWith("chunk-ver-old")) {
                return CitationValidation.fail(chunkId, chunk.chunk().getVersionId(),
                        ClaimEdge.FAIL_VERSION_NOT_CURRENT);
            }
            return CitationValidation.ok(chunkId, chunk.chunk().getVersionId());
        });
        return validator;
    }

    private List<RetrievedChunk> buildRetrieved(JsonNode sample, Map<String, JsonNode> evidence, String spaceId) {
        String category = sample.get("category").asText();
        List<RetrievedChunk> retrieved = new ArrayList<>();
        if ("conflict".equals(category)) {
            retrieved.add(chunk("chunk-conflict-a", "doc-conflict-a", "release",
                    "变更冻结期从每周五 18:00 开始，紧急修复需研发负责人、运维负责人和技术总监三方批准。"));
            retrieved.add(chunk("chunk-conflict-b", "doc-conflict-b", "release",
                    "变更冻结期从每周五 20:00 开始，紧急修复需研发负责人与值班经理双方批准。"));
            return retrieved;
        }
        if ("invalid-citation".equals(category)) {
            String fakeChunk = sample.get("invalidCitation").get("chunkId").asText();
            retrieved.add(chunk(fakeChunk, "doc-refund", spaceId, "出发前 72 小时及以上提出退改：免收平台服务费。"));
            return retrieved;
        }
        String prefix = "version".equals(category) ? "chunk-ver-old" : "chunk";
        int index = 0;
        for (JsonNode citedId : sample.withArray("citedEvidenceIds")) {
            JsonNode record = evidence.get(citedId.asText());
            assertThat(record).as("证据存在: %s", citedId.asText()).isNotNull();
            String versionId = "version".equals(category) ? "ver-old" : "ver-" + citedId.asText();
            retrieved.add(chunk(prefix + "-" + (index++), record.get("docKey").asText(), spaceId,
                    record.get("excerpt").asText()));
            // 用实际生成的 id/version 覆盖，保证与 validator 约定一致
            Chunk chunk = retrieved.get(retrieved.size() - 1).chunk();
            ReflectionTestUtils.setField(chunk, "versionId", versionId);
        }
        return retrieved;
    }

    private static RetrievedChunk chunk(String id, String documentId, String spaceId, String content) {
        Chunk chunk = new Chunk("ver-" + id, spaceId, documentId, content, 0);
        ReflectionTestUtils.setField(chunk, "id", id);
        return RetrievedChunk.fromDatabase(chunk, 0.5);
    }

    private Map<String, JsonNode> loadEvidence() throws IOException {
        Map<String, JsonNode> evidence = new LinkedHashMap<>();
        for (JsonNode node : loadLines(EVIDENCE)) {
            evidence.put(node.get("evidenceId").asText(), node);
        }
        return evidence;
    }

    private List<JsonNode> loadLines(Path path) throws IOException {
        List<JsonNode> nodes = new ArrayList<>();
        for (String line : Files.readAllLines(path, StandardCharsets.UTF_8)) {
            if (!line.isBlank()) {
                nodes.add(json.readTree(line));
            }
        }
        return nodes;
    }
}
