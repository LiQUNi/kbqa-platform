package com.kbqa.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S4-A：claim 级事实集自校验（不依赖被测业务代码）。
 *
 * <p>校验的是“标注本身是否自洽、能否被原文反证”，不是答案生成质量：
 * <ul>
 *   <li>ID/枚举/引用完整性；</li>
 *   <li>SUPPORTED claim 的 {@code requiredNumbers} 必须逐字出现在对应证据原文（derived 需可复算）；</li>
 *   <li>状态与 reason 配套；冲突负例指向本阶段合成材料且不引用 S1 语料；</li>
 *   <li>覆盖 ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR 五类，避免只测顺利路径。</li>
 * </ul>
 *
 * <p>只读 docs/ 下文件，不写冻结数据、不调用模型。
 */
class S4ClaimFactSetTest {

    private static final Path ROOT = Path.of("docs/kbqa-optimization-v1");
    private static final Path CLAIMS = ROOT.resolve("eval/s4-claim-fact-set.jsonl");
    private static final Path EVIDENCE = ROOT.resolve("data/eval/evidence.jsonl");
    private static final Path CONFLICT_FIXTURE =
            ROOT.resolve("stages/s4-answer-trust/data/synthetic-conflict-policy.md");

    private static final Set<String> STATUSES =
            Set.of("ANSWERED", "CLARIFY", "ABSTAIN", "CONFLICT", "ERROR");
    private static final Set<String> REASONS = Set.of(
            "NO_EVIDENCE", "WRONG_PREMISE", "MISSING_CONDITION", "OUT_OF_SCOPE", "PERMISSION_DENIED",
            "VERSION_SUPERSEDED", "UNSUPPORTED_CLAIM", "CONDITION_EXPANDED", "MANUAL_REVIEW",
            "GENERATION_FAILED", "VALIDATION_TIMEOUT", "INVALID_CITATION");
    private static final Set<String> SUPPORTS =
            Set.of("SUPPORTED", "UNSUPPORTED", "PARTIAL", "NOT_LOCATED");

    private final ObjectMapper json = new ObjectMapper();

    @Test
    void claimFactSetIsInternallyConsistentAndTraceableToFrozenEvidence() throws IOException {
        Map<String, String> excerpts = loadExcerpts();
        List<JsonNode> samples = loadLines(CLAIMS);
        assertThat(samples).as("claim 事实集不应为空").hasSizeGreaterThanOrEqualTo(15);

        Set<String> sampleIds = new HashSet<>();
        Set<String> categories = new HashSet<>();
        Set<String> statuses = new HashSet<>();
        int claimCount = 0;

        for (JsonNode sample : samples) {
            String sampleId = text(sample, "sampleId");
            assertThat(sampleIds.add(sampleId)).as("sampleId 唯一: %s", sampleId).isTrue();
            categories.add(text(sample, "category"));

            String status = text(sample, "expectedStatus");
            assertThat(STATUSES).as("%s 的 expectedStatus", sampleId).contains(status);
            statuses.add(status);
            String reason = sample.hasNonNull("expectedReason") ? sample.get("expectedReason").asText() : null;
            if ("ANSWERED".equals(status)) {
                assertThat(reason).as("%s 为 ANSWERED 时不应有 reason", sampleId).isNull();
            } else {
                assertThat(reason).as("%s 非 ANSWERED 必须有 reason", sampleId).isNotNull();
                assertThat(REASONS).as("%s 的 reason", sampleId).contains(reason);
            }
            assertThat(text(sample, "annotator")).as("标注来源必须显式，不冒充人工").isIn("AI-authored", "human");

            Set<String> cited = new HashSet<>();
            for (JsonNode citedId : sample.withArray("citedEvidenceIds")) {
                String id = citedId.asText();
                assertThat(excerpts).as("%s 引用的证据 %s 必须存在于 evidence.jsonl", sampleId, id)
                        .containsKey(id);
                cited.add(id);
            }

            if (sample.hasNonNull("syntheticFixture")) {
                assertThat(cited).as("%s 冲突负例不应引用 S1 语料", sampleId).isEmpty();
                assertThat(CONFLICT_FIXTURE).exists();
            }

            Set<String> claimIds = new HashSet<>();
            for (JsonNode claim : sample.withArray("claims")) {
                claimCount++;
                String claimId = text(claim, "claimId");
                assertThat(claimIds.add(claimId)).as("%s 内 claimId 唯一", sampleId).isTrue();
                assertThat(SUPPORTS).as("%s/%s support", sampleId, claimId)
                        .contains(text(claim, "support"));

                String evidenceId = text(claim, "evidenceId");
                assertThat(cited).as("%s/%s 的 evidenceId 必须在 citedEvidenceIds 内", sampleId, claimId)
                        .contains(evidenceId);

                if ("SUPPORTED".equals(text(claim, "support"))) {
                    String excerpt = excerpts.get(evidenceId);
                    assertThat(excerpt).as("证据原文存在").isNotNull();
                    for (JsonNode number : claim.withArray("requiredNumbers")) {
                        assertThat(excerpt)
                                .as("%s/%s 的数字 '%s' 必须逐字出现在证据 %s 原文",
                                        sampleId, claimId, number.asText(), evidenceId)
                                .contains(number.asText());
                    }
                    for (JsonNode condition : claim.withArray("requiredConditions")) {
                        assertThat(excerpt)
                                .as("%s/%s 的条件 '%s' 必须出现在证据原文", sampleId, claimId, condition.asText())
                                .contains(condition.asText().replace(" ", " "));
                    }
                }
            }

            if ("ANSWERED".equals(status)) {
                assertThat(sample.get("claims").size())
                        .as("%s 为 ANSWERED 至少要有 1 条 claim", sampleId).isGreaterThan(0);
            }
        }

        assertThat(statuses).as("必须覆盖五种输出状态，不能只测顺利路径").containsAll(STATUSES);
        System.out.printf("S4 claim fact set: %d samples, %d claims, categories=%s, statuses=%s%n",
                samples.size(), claimCount, new TreeSet<>(categories), new TreeSet<>(statuses));
    }

    @Test
    void syntheticConflictFixtureCarriesBothMutuallyExclusiveRules() throws IOException {
        String text = Files.readString(CONFLICT_FIXTURE, StandardCharsets.UTF_8);
        assertThat(text).contains("合成测试材料");
        assertThat(text).contains("每周五 18:00");
        assertThat(text).contains("每周五 20:00");
        assertThat(text).contains("CONFLICT(MANUAL_REVIEW)");
        assertThat(text).as("不得把合成材料说成真实政策").contains("不代表任何真实企业制度");
    }

    private Map<String, String> loadExcerpts() throws IOException {
        Map<String, String> excerpts = new HashMap<>();
        for (JsonNode node : loadLines(EVIDENCE)) {
            excerpts.put(node.get("evidenceId").asText(), node.get("excerpt").asText());
        }
        return excerpts;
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

    private static String text(JsonNode node, String field) {
        assertThat(node.hasNonNull(field)).as("字段 %s 必须存在", field).isTrue();
        return node.get(field).asText();
    }
}
