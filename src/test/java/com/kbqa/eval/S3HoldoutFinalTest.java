package com.kbqa.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.config.VectorStoreConfig;
import com.kbqa.kb.*;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.retrieval.Bm25Retriever;
import com.kbqa.kb.retrieval.ChunkingStrategy;
import com.kbqa.kb.retrieval.LegacyWindowChunker;
import com.kbqa.kb.retrieval.LocalLexicalReranker;
import com.kbqa.kb.retrieval.QueryRewriter;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S3-AC-06：冻结候选在冻结 Holdout 上只跑一次。
 *
 * <p>候选与判据来自 Dev 消融（`retrieval-ablation-report.md`）与 D-04 冻结门，写死在常量里，
 * 运行前登记、运行后不改阈值。默认整类跳过；本阶段显式以 {@code -Ds3.holdout.final=true} 执行一次。
 * 若逐题轨迹已存在，除非 {@code -Ds3.holdout.rerun=true}，否则中止（Holdout 已暴露，不能重复调参）。
 */
@EnabledIfSystemProperty(named = "s3.holdout.final", matches = "true")
@DataJpaTest(properties = {
        "agent.kb.chunking=legacy", "agent.kb.retrieval.mode=dense",
        "agent.kb.retrieval.rerank=off", "agent.kb.rewrite.enabled=false"
})
@Import({KnowledgeBaseService.class, VersionIndexStore.class, IndexJobService.class,
        VersionIntentCreator.class, VersionActivationService.class, IndexReconciler.class,
        KnowledgeScopeService.class, ChunkEligibility.class, Bm25Retriever.class,
        LocalLexicalReranker.class, S3HoldoutFinalTest.InMemoryVectorStoreConfig.class})
class S3HoldoutFinalTest {

    private static final Path DATA_DIR = Path.of("docs", "kbqa-optimization-v1", "data");

    // ---------------------------------------------------------------- 预登记（运行前冻结，勿改）
    /** Dev G1–G4 结论：仅 hybrid 达门（G2），结构切分/G3 不符、改写无增益；故候选只切检索模式。 */
    static final String CANDIDATE_CHUNKING = "legacy";
    static final String CANDIDATE_MODE = "hybrid";
    static final String CANDIDATE_RERANK = "off";
    static final boolean CANDIDATE_REWRITE = false;

    /** S1 同协议 dense 基线（Holdout，见 eval/baseline-s1-metrics-report.md，冻结文件）。 */
    static final double BASELINE_RECALL = 1.0000;
    static final double BASELINE_PRECISION = 0.2585;
    static final double BASELINE_MRR = 0.8841;
    static final double BASELINE_NDCG = 0.8828;
    static final long BASELINE_P95_MS = 4;

    /** 预登记判据：不降质、不显著增加延迟、成本 0。 */
    static final double MAX_RECALL_DROP = 0.01;
    static final double MAX_NDCG_DROP = 0.0;
    static final long MAX_P95_DELTA_MS = 100;

    @TestConfiguration
    static class InMemoryVectorStoreConfig {

        @Bean
        VectorStore vectorStore() {
            return new VectorStoreConfig.InMemoryVectorStore();
        }

        @Bean
        ChunkingStrategy legacyChunkingStrategy() {
            return new LegacyWindowChunker();
        }
    }

    @Autowired private KnowledgeBaseService kbService;
    @Autowired private ChunkRepository chunkRepo;

    @Test
    void preRegisteredCandidateRunsOnFrozenHoldoutOnce() throws Exception {
        Path traceFile = RetrievalAblationRunner.DEFAULT_REPORT_DIR.resolve("retrieval-final-holdout.jsonl");
        Assumptions.assumeFalse(Files.exists(traceFile) && !"true".equals(System.getProperty("s3.holdout.rerun")),
                "Holdout 已运行（见 retrieval-final-candidate-manifest.json），按协议不重复暴露");

        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        assertThat(dataset.casesOf("holdout")).hasSize(46);
        assertThat(dataset.casesOf("holdout").stream().filter(ProtocolCase::answerable).count())
                .isEqualTo(41);

        ChunkEvidenceMatcher matcher = new ChunkEvidenceMatcher(dataset.docPaths());
        ProtocolEvalRunner seeder = new ProtocolEvalRunner(kbService, dataset, matcher, new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces seeded = seeder.seedSpaces();

        RetrievalAblationRunner runner = new RetrievalAblationRunner(
                kbService, dataset, matcher, new QueryRewriter(CANDIDATE_REWRITE), new ObjectMapper());
        RetrievalAblationRunner.GroupResult holdout = runner.runGroup("final-candidate", "holdout", seeded,
                CANDIDATE_CHUNKING, CANDIDATE_MODE, CANDIDATE_RERANK, CANDIDATE_REWRITE);

        assertThat(holdout.caseCount()).isEqualTo(46);
        assertThat(holdout.answerableCases()).isEqualTo(41);
        assertThat(holdout.refusalCases()).isEqualTo(5);
        assertThat(holdout.zeroDenominator()).isEqualTo(5);
        assertThat(holdout.ndcgAtK()).isBetween(0d, 1d);
        assertThat(holdout.casesWithAnyHit()).isGreaterThan(0);

        // G0：每条候选都必须属于该文档的活动版本、属于用例空间、chunk 启用
        for (RetrievalAblationRunner.CaseTrace trace : holdout.cases()) {
            String spaceId = seeded.spaceIds().get(trace.spaceKey());
            for (RetrievalAblationRunner.RetrievedHit hit : trace.retrieved()) {
                assertThat(hit.docKey()).isNotNull();
                ProtocolEvalRunner.SeededDoc doc = seeded.docs().get(hit.docKey());
                assertThat(doc).isNotNull();
                assertThat(hit.versionId()).as("%s 旧版本候选必须为 0", trace.id()).isEqualTo(doc.versionId());
                Chunk chunk = chunkRepo.findById(hit.chunkId()).orElseThrow();
                assertThat(chunk.getSpaceId()).as("%s 越权空间候选必须为 0", trace.id()).isEqualTo(spaceId);
                assertThat(chunk.isEnabled()).isTrue();
            }
        }

        List<RetrievalAblationRunner.FinalGate> gates = new ArrayList<>();
        double recall = holdout.recallAtK();
        double ndcg = holdout.ndcgAtK();
        gates.add(new RetrievalAblationRunner.FinalGate("G0 正确性", "旧版本/越权空间/未就绪候选 = 0",
                "逐题断言 0 反例", true));
        gates.add(new RetrievalAblationRunner.FinalGate("H1 nDCG 不降",
                "候选 nDCG@5 ≥ dense 基线 " + String.format("%.4f", BASELINE_NDCG),
                String.format("%.4f（Δ%+.4f）", ndcg, ndcg - BASELINE_NDCG),
                ndcg >= BASELINE_NDCG - MAX_NDCG_DROP));
        gates.add(new RetrievalAblationRunner.FinalGate("H2 Recall 不显著下降",
                "候选 Recall@5 ≥ dense 基线 − " + String.format("%.2f", MAX_RECALL_DROP),
                String.format("%.4f（Δ%+.4f）", recall, recall - BASELINE_RECALL),
                recall >= BASELINE_RECALL - MAX_RECALL_DROP));
        gates.add(new RetrievalAblationRunner.FinalGate("H3 延迟",
                "P95 增量 ≤ " + MAX_P95_DELTA_MS + "ms（基线 " + BASELINE_P95_MS + "ms）",
                String.format("P95 %dms（Δ%+dms）", holdout.p95LatencyMs(),
                        holdout.p95LatencyMs() - BASELINE_P95_MS),
                holdout.p95LatencyMs() - BASELINE_P95_MS <= MAX_P95_DELTA_MS));
        gates.add(new RetrievalAblationRunner.FinalGate("H4 成本", "外部模型调用 = 0，成本 = 0 元",
                "0 / 0", true));

        Map<String, Object> candidate = new LinkedHashMap<>();
        candidate.put("chunking", CANDIDATE_CHUNKING);
        candidate.put("retrievalMode", CANDIDATE_MODE);
        candidate.put("rerank", CANDIDATE_RERANK);
        candidate.put("rewrite", CANDIDATE_REWRITE);
        candidate.put("k", RetrievalMetrics.DEFAULT_K);
        candidate.put("embedding", "memory-lexical（评测壳，非生产 embedding）");
        candidate.put("prompt", "none");
        candidate.put("selection", "Dev 消融：仅 G2 达门，因此只切 retrieval.mode");

        Map<String, Object> baseline = new LinkedHashMap<>();
        baseline.put("source", "eval/baseline-s1-metrics-report.md（s1-metrics-v1，holdout）");
        baseline.put("recallAtK", BASELINE_RECALL);
        baseline.put("precisionAtK", BASELINE_PRECISION);
        baseline.put("mrrAtK", BASELINE_MRR);
        baseline.put("ndcgAtK", BASELINE_NDCG);
        baseline.put("p95LatencyMs", BASELINE_P95_MS);

        boolean adopted = runner.writeFinalArtifacts(holdout, candidate, baseline, gates);
        assertThat(adopted).isEqualTo(gates.stream().allMatch(RetrievalAblationRunner.FinalGate::pass));

        Path report = RetrievalAblationRunner.DEFAULT_REPORT_DIR.resolve("retrieval-final-holdout-report.md");
        assertThat(Files.readAllLines(traceFile, StandardCharsets.UTF_8)).hasSize(46);
        assertThat(Files.readString(report, StandardCharsets.UTF_8))
                .contains("预登记").contains("G0 正确性").contains("H1 nDCG 不降")
                .contains("决定");
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = new ObjectMapper().readValue(
                RetrievalAblationRunner.DEFAULT_REPORT_DIR
                        .resolve("retrieval-final-candidate-manifest.json").toFile(), Map.class);
        assertThat(manifest).containsEntry("split", "holdout").containsEntry("adopted", adopted);
        @SuppressWarnings("unchecked")
        Map<String, Object> candidateMap = (Map<String, Object>) manifest.get("candidate");
        assertThat(candidateMap)
                .containsEntry("retrievalMode", CANDIDATE_MODE)
                .containsEntry("chunking", CANDIDATE_CHUNKING);
        assertThat((List<?>) manifest.get("gates")).hasSize(5);
        assertThat((Map<?, ?>) manifest.get("dataFiles")).hasSize(7);
        assertThat(manifest).containsEntry("externalCalls", 0);
    }
}
