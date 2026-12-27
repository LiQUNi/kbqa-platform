package com.kbqa.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.config.VectorStoreConfig;
import com.kbqa.gateway.SemanticCache;
import com.kbqa.kb.*;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import com.kbqa.kb.repository.KnowledgeSpaceRepository;
import com.kbqa.kb.retrieval.Bm25Retriever;
import com.kbqa.kb.retrieval.ChunkingStrategy;
import com.kbqa.kb.retrieval.LegacyWindowChunker;
import com.kbqa.kb.retrieval.LocalLexicalReranker;
import com.kbqa.kb.retrieval.QueryRewriter;
import com.kbqa.kb.retrieval.StructuralChunker;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S3-AC-05：Dev 上五组消融（dense / bm25 / hybrid / +rerank / +rewrite）与 F 组（legacy vs structural）。
 *
 * <p>环境与 {@link ProtocolBaselineRunTest} 相同（H2 + memory 词法向量库，无外部模型，成本 0）。
 * 结构化切分用同一组仓库、同一向量库，只是把 `VersionIntentCreator` 换成 {@link StructuralChunker}，
 * 并给空间名加后缀，因此两套切分可以并存对照，只差切分这一个变量。
 */
@DataJpaTest(properties = {
        "agent.kb.chunking=legacy", "agent.kb.retrieval.mode=dense",
        "agent.kb.retrieval.rerank=off", "agent.kb.rewrite.enabled=false"
})
@Import({KnowledgeBaseService.class, VersionIndexStore.class, IndexJobService.class,
        VersionIntentCreator.class, VersionActivationService.class, IndexReconciler.class,
        KnowledgeScopeService.class, ChunkEligibility.class, Bm25Retriever.class,
        LocalLexicalReranker.class, S3AblationDevTest.InMemoryVectorStoreConfig.class})
class S3AblationDevTest {

    private static final Path DATA_DIR = Path.of("docs", "kbqa-optimization-v1", "data");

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
    @Autowired private VersionIntentCreator intentCreator;
    @Autowired private KnowledgeSpaceRepository spaceRepo;
    @Autowired private DocumentRepository docRepo;
    @Autowired private DocumentVersionRepository versionRepo;
    @Autowired private ChunkRepository chunkRepo;
    @Autowired private VectorStore vectorStore;
    @Autowired private VersionIndexStore indexStore;
    @Autowired private IndexJobService jobs;
    @Autowired private VersionActivationService activation;
    @Autowired private IndexReconciler reconciler;
    @Autowired private KnowledgeScopeService scopeService;
    @Autowired private ObjectProvider<SemanticCache> cacheProvider;
    @Autowired private ChunkEligibility eligibility;
    @Autowired private Bm25Retriever bm25Retriever;
    @Autowired private LocalLexicalReranker reranker;

    @Test
    void devAblationFiveGroupsPlusStructuralFGroupAreAttributable() throws Exception {
        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        assertThat(dataset.casesOf("dev")).hasSize(133);
        assertThat(dataset.casesOf("dev").stream().filter(ProtocolCase::multiTurn).count())
                .as("G4 需要多轮子集").isGreaterThan(0);

        // 同一组仓库/向量库上再建一个“结构化切分”的服务实例，用于 F 组（只换切分）
        VersionIntentCreator structuralIntent = new VersionIntentCreator(
                docRepo, versionRepo, chunkRepo, new StructuralChunker());
        KnowledgeBaseService structuralKb = new KnowledgeBaseService(
                spaceRepo, docRepo, versionRepo, chunkRepo, vectorStore, indexStore, jobs,
                structuralIntent, activation, reconciler, scopeService, cacheProvider, eligibility,
                bm25Retriever, reranker, "dense", "off");

        ChunkEvidenceMatcher matcher = new ChunkEvidenceMatcher(dataset.docPaths());
        ProtocolEvalRunner seeder = new ProtocolEvalRunner(kbService, dataset, matcher, new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces legacy = seeder.seedSpaces();
        ProtocolEvalRunner.SeededSpaces structural = seeder.seedSpaces(structuralKb, " (structural)");

        // S3-AC-01 的映射口径在 structural 上逐块复核：内容逐字等于原文区间、hash 一致
        int structuralChunks = 0;
        for (ProtocolEvalRunner.SeededDoc doc : structural.docs().values()) {
            List<Chunk> chunks = chunkRepo.findByVersionId(doc.versionId());
            assertThat(chunks).as("%s 结构化切分不得为空", doc.docKey()).isNotEmpty();
            for (Chunk chunk : chunks) {
                assertThat(chunk.getCharStart()).as("%s/%d charStart", doc.docKey(), chunk.getChunkIndex()).isNotNull();
                assertThat(chunk.getCharEnd()).isNotNull();
                assertThat(chunk.getContentHash()).isEqualTo(sha256Hex(chunk.getContent()));
                assertThat(matcher.aligned(doc.docKey(), chunk.getCharStart(), chunk.getCharEnd(), chunk.getContent()))
                        .as("%s chunk %d 与原文区间不一致", doc.docKey(), chunk.getChunkIndex())
                        .isTrue();
                structuralChunks++;
            }
        }
        assertThat(structuralChunks).isGreaterThan(0);

        RetrievalAblationRunner runner = new RetrievalAblationRunner(
                kbService, dataset, matcher, new QueryRewriter(true), new ObjectMapper());
        List<RetrievalAblationRunner.GroupResult> groups = new ArrayList<>();
        groups.add(assertG0(runner.runGroup("dense", "dev", legacy, "legacy", "dense", "off", false), legacy));
        groups.add(assertG0(runner.runGroup("bm25", "dev", legacy, "legacy", "bm25", "off", false), legacy));
        groups.add(assertG0(runner.runGroup("hybrid", "dev", legacy, "legacy", "hybrid", "off", false), legacy));
        groups.add(assertG0(runner.runGroup("hybrid-rerank", "dev", legacy, "legacy", "hybrid", "local", false), legacy));
        groups.add(assertG0(runner.runGroup("hybrid-rerank-rewrite", "dev", legacy, "legacy", "hybrid", "local", true), legacy));
        groups.add(assertG0(runner.runGroup("f-structural", "dev", structural, "structural", "dense", "off", false), structural));

        for (RetrievalAblationRunner.GroupResult group : groups) {
            assertThat(group.caseCount()).isEqualTo(133);
            assertThat(group.answerableCases()).isEqualTo(123);
            assertThat(group.zeroDenominator()).isEqualTo(10);
            assertThat(group.latencySamples()).isEqualTo(133);
            assertThat(group.ndcgAtK()).isBetween(0d, 1d);
            assertThat(group.recallAtK()).isBetween(0d, 1d);
            assertThat(group.casesWithAnyHit()).isGreaterThan(0);
        }
        // 改写组只对已生效的改写做条件复核，损伤必须为 0
        RetrievalAblationRunner.GroupResult rewriteGroup = groups.get(4);
        assertThat(rewriteGroup.conditionDamageCases()).isZero();
        assertThat(rewriteGroup.rewriteFallbackCases() + rewriteGroup.rewriteAppliedCases()).isEqualTo(133);

        Map<String, Object> chunking = new LinkedHashMap<>();
        chunking.put("legacy", chunkingSummary(legacy));
        chunking.put("structural", chunkingSummary(structural));
        RetrievalAblationRunner.GateReport gates = runner.writeArtifacts(groups, chunking);

        // 已落盘：每组 133 行逐题轨迹 + 报告 + manifest（数据/代码 hash 齐全）
        for (RetrievalAblationRunner.GroupResult group : groups) {
            Path jsonl = RetrievalAblationRunner.DEFAULT_REPORT_DIR
                    .resolve("retrieval-ablation-" + group.group() + ".jsonl");
            assertThat(Files.readAllLines(jsonl, StandardCharsets.UTF_8)).hasSize(133);
        }
        Path report = RetrievalAblationRunner.DEFAULT_REPORT_DIR.resolve("retrieval-ablation-report.md");
        assertThat(Files.readString(report, StandardCharsets.UTF_8))
                .contains("S3 检索消融报告")
                .contains("G1 结构切分").contains("G2 Hybrid+RRF")
                .contains("G3 Rerank").contains("G4 Rewrite")
                .contains("Recall@5");
        @SuppressWarnings("unchecked")
        Map<String, Object> manifest = new ObjectMapper().readValue(
                RetrievalAblationRunner.DEFAULT_REPORT_DIR
                        .resolve("retrieval-ablation-manifest.json").toFile(), Map.class);
        assertThat(manifest).containsEntry("protocolVersion", "s1-metrics-v1");
        assertThat(manifest.get("k")).isEqualTo(5);
        assertThat((List<?>) manifest.get("groups")).hasSize(6);
        assertThat((Map<?, ?>) manifest.get("dataFiles")).hasSize(7);
        assertThat((Map<?, ?>) manifest.get("codeFiles")).hasSize(17);
        assertThat(manifest).containsEntry("externalCalls", 0);
        assertThat((List<?>) manifest.get("gates")).hasSize(4);
        assertThat(gates.gates()).hasSize(4);

        // 可复跑：同配置再跑一次 dense，聚合指标必须完全一致
        RetrievalAblationRunner.GroupResult replay =
                runner.runGroup("dense", "dev", legacy, "legacy", "dense", "off", false);
        RetrievalAblationRunner.GroupResult dense = groups.get(0);
        assertThat(replay.recallAtK()).isEqualTo(dense.recallAtK());
        assertThat(replay.precisionAtK()).isEqualTo(dense.precisionAtK());
        assertThat(replay.mrrAtK()).isEqualTo(dense.mrrAtK());
        assertThat(replay.ndcgAtK()).isEqualTo(dense.ndcgAtK());
    }

    /**
     * G0 正确性硬门：每条候选都必须属于该文档在本次播种的活动版本、属于用例所在空间、chunk 处于启用态。
     */
    private RetrievalAblationRunner.GroupResult assertG0(RetrievalAblationRunner.GroupResult group,
                                                         ProtocolEvalRunner.SeededSpaces seeded) {
        for (RetrievalAblationRunner.CaseTrace trace : group.cases()) {
            String spaceId = seeded.spaceIds().get(trace.spaceKey());
            for (RetrievalAblationRunner.RetrievedHit hit : trace.retrieved()) {
                assertThat(hit.docKey()).as("%s/%s 候选必须来自协议语料", group.group(), trace.id()).isNotNull();
                ProtocolEvalRunner.SeededDoc doc = seeded.docs().get(hit.docKey());
                assertThat(doc).as("%s/%s 的 docKey 未播种", group.group(), trace.id()).isNotNull();
                assertThat(hit.versionId()).as("%s/%s 旧版本候选必须为 0", group.group(), trace.id())
                        .isEqualTo(doc.versionId());
                Chunk chunk = chunkRepo.findById(hit.chunkId()).orElseThrow();
                assertThat(chunk.getSpaceId()).as("%s/%s 越权空间候选必须为 0", group.group(), trace.id())
                        .isEqualTo(spaceId);
                assertThat(chunk.isEnabled()).isTrue();
            }
        }
        return group;
    }

    private Map<String, Object> chunkingSummary(ProtocolEvalRunner.SeededSpaces seeded) {
        Map<String, Integer> perDoc = new LinkedHashMap<>();
        int total = 0;
        for (Map.Entry<String, ProtocolEvalRunner.SeededDoc> entry : seeded.docs().entrySet()) {
            int count = chunkRepo.findByVersionId(entry.getValue().versionId()).size();
            perDoc.put(entry.getKey(), count);
            total += count;
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("totalChunks", total);
        summary.put("documents", perDoc);
        return summary;
    }

    private static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
