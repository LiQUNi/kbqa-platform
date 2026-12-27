package com.kbqa.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.config.VectorStoreConfig;
import com.kbqa.kb.IndexJobService;
import com.kbqa.kb.IndexReconciler;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.KnowledgeScopeService;
import com.kbqa.kb.VersionActivationService;
import com.kbqa.kb.VersionIndexStore;
import com.kbqa.kb.VersionIntentCreator;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S1-AC-06：在同一冻结协议下跑“未改造检索”对照，并落盘可重放证据。
 *
 * <p>环境：H2 内存库（{@code src/test/resources/application.yml}）+ memory 词法向量库，
 * 不启动 Web、不加载 .env、不调用外部模型，成本 0。
 *
 * <p>这个测试同时是复跑入口：`mvn -Dtest=ProtocolBaselineRunTest test`。
 */
@DataJpaTest(properties = {"agent.kb.chunking=legacy", "agent.kb.retrieval.mode=dense"})
@Import({KnowledgeBaseService.class, VersionIndexStore.class, IndexJobService.class,
        VersionIntentCreator.class, VersionActivationService.class, IndexReconciler.class,
        KnowledgeScopeService.class, com.kbqa.kb.ChunkEligibility.class,
        com.kbqa.kb.retrieval.Bm25Retriever.class,
        com.kbqa.kb.retrieval.LocalLexicalReranker.class,
        ProtocolBaselineRunTest.InMemoryVectorStoreConfig.class})
class ProtocolBaselineRunTest {

    private static final Path DATA_DIR = Path.of("docs", "kbqa-optimization-v1", "data");

    @TestConfiguration
    static class InMemoryVectorStoreConfig {

        @Bean
        VectorStore vectorStore() {
            return new VectorStoreConfig.InMemoryVectorStore();
        }

        @Bean
        com.kbqa.kb.retrieval.ChunkingStrategy legacyChunkingStrategy() {
            return new com.kbqa.kb.retrieval.LegacyWindowChunker();
        }
    }

    @Autowired
    private KnowledgeBaseService kbService;

    @Autowired
    private ChunkRepository chunkRepository;

    @Test
    void runsFrozenProtocolBaselineAndWritesReplayableArtifacts() throws Exception {
        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        assertThat(dataset.cases()).hasSize(179);
        assertThat(dataset.casesOf("dev")).hasSize(133);
        assertThat(dataset.casesOf("holdout")).hasSize(46);
        assertThat(dataset.evidence()).hasSize(73);
        assertThat(dataset.qrels()).hasSize(164);
        assertThat(dataset.spec().k()).isEqualTo(5);
        assertThat(dataset.spec().spaces()).hasSize(6);

        ChunkEvidenceMatcher matcher = new ChunkEvidenceMatcher(dataset.docPaths());
        ProtocolEvalRunner runner = new ProtocolEvalRunner(kbService, dataset, matcher, new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces seeded = runner.seedSpaces();

        // 对齐自检：库里的每个 chunk 必须等于原文对应字符区间，否则指标会在错误的映射上计算
        int checkedChunks = 0;
        for (ProtocolEvalRunner.SeededDoc doc : seeded.docs().values()) {
            for (Chunk chunk : chunkRepository.findByVersionId(doc.versionId())) {
                assertThat(matcher.aligned(doc.docKey(), chunk.getChunkIndex(), chunk.getContent()))
                        .as("%s chunk %d 与原文对应区间不一致", doc.docKey(), chunk.getChunkIndex())
                        .isTrue();
                checkedChunks++;
            }
        }
        assertThat(checkedChunks).isGreaterThan(16);

        ProtocolEvalRunner.SplitResult dev = runner.runSplit("dev", seeded);
        ProtocolEvalRunner.SplitResult holdout = runner.runSplit("holdout", seeded);

        assertThat(dev.caseCount()).isEqualTo(133);
        assertThat(dev.refusalCases()).isEqualTo(10);
        assertThat(dev.zeroDenominator()).isEqualTo(10);
        assertThat(dev.idcgZero()).isEqualTo(10);
        assertThat(dev.multiEvidenceCases()).isEqualTo(12);
        assertThat(dev.latencySamples()).isEqualTo(133);
        assertThat(holdout.caseCount()).isEqualTo(46);
        assertThat(holdout.refusalCases()).isEqualTo(5);
        assertThat(holdout.zeroDenominator()).isEqualTo(5);
        assertThat(holdout.multiEvidenceCases()).isEqualTo(4);
        assertThat(holdout.latencySamples()).isEqualTo(46);

        // 链路真的工作：否则“全 0 分”也可能是没检索到任何东西
        assertThat(dev.casesWithAnyHit()).isGreaterThan(0);
        assertThat(dev.recallAtK()).isBetween(0d, 1d);
        assertThat(dev.precisionAtK()).isBetween(0d, 1d);
        assertThat(dev.mrrAtK()).isBetween(0d, 1d);
        assertThat(dev.ndcgAtK()).isBetween(0d, 1d);
        assertThat(dev.docHitAt5Rate()).isBetween(0d, 1d);
        assertThat(dev.p95LatencyMs()).isGreaterThanOrEqualTo(0L);
        assertThat(holdout.recallAtK()).isBetween(0d, 1d);
        assertThat(holdout.docHitAt5Rate()).isBetween(0d, 1d);

        // 逐题轨迹的自洽性：排名连续、不超过 K、命中证据都在必需集合里
        for (ProtocolEvalRunner.CaseTrace trace : dev.cases()) {
            assertThat(trace.retrieved()).hasSizeLessThanOrEqualTo(5);
            for (int i = 0; i < trace.retrieved().size(); i++) {
                assertThat(trace.retrieved().get(i).rank()).isEqualTo(i + 1);
                assertThat(trace.requiredEvidence()).containsAll(trace.retrieved().get(i).matchedEvidence());
            }
            if (trace.recallAtK() != null) {
                assertThat(trace.matchedEvidence().size() + trace.missedEvidence().size())
                        .isEqualTo(trace.requiredEvidence().size());
                assertThat(trace.recallAtK()).isBetween(0d, 1d);
                assertThat(trace.mrrAtK()).isBetween(0d, 1d);
                assertThat(trace.ndcgAtK()).isBetween(0d, 1d);
            }
        }

        runner.writeArtifacts(List.of(dev, holdout), seeded);

        Path devJsonl = ProtocolEvalRunner.DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-dev.jsonl");
        Path holdoutJsonl = ProtocolEvalRunner.DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-holdout.jsonl");
        Path report = ProtocolEvalRunner.DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-report.md");
        Path manifestFile = ProtocolEvalRunner.DEFAULT_REPORT_DIR.resolve("baseline-s1-metrics-manifest.json");
        assertThat(Files.readAllLines(devJsonl, StandardCharsets.UTF_8)).hasSize(133);
        assertThat(Files.readAllLines(holdoutJsonl, StandardCharsets.UTF_8)).hasSize(46);
        assertThat(Files.readString(report, StandardCharsets.UTF_8))
                .contains("s1-metrics-v1")
                .contains("未改造")
                .contains("Recall@5");
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = new ObjectMapper().readValue(manifestFile.toFile(), Map.class);
        assertThat(manifest).containsEntry("protocolVersion", "s1-metrics-v1");
        assertThat(manifest.get("k")).isEqualTo(5);
        assertThat((Map<?, ?>) manifest.get("dataFiles")).hasSize(7);
        assertThat((Map<?, ?>) manifest.get("codeFiles")).hasSize(8);
        assertThat(manifest).containsEntry("externalCalls", 0);

        // 可复跑：同一环境再跑一次 dev，聚合指标必须完全一致
        ProtocolEvalRunner.SplitResult replay = runner.runSplit("dev", seeded);
        assertThat(replay.recallAtK()).isEqualTo(dev.recallAtK());
        assertThat(replay.precisionAtK()).isEqualTo(dev.precisionAtK());
        assertThat(replay.mrrAtK()).isEqualTo(dev.mrrAtK());
        assertThat(replay.ndcgAtK()).isEqualTo(dev.ndcgAtK());
        assertThat(replay.casesWithAnyHit()).isEqualTo(dev.casesWithAnyHit());
    }
}
