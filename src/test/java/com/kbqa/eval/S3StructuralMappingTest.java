package com.kbqa.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S3-AC-01 的映射证据：结构切分后的 chunk 必须能回到原文，冻结 qrels 的每条证据都能被定位。
 *
 * <p>这是 H2 + memory 的测试层证据（不证明真实 MySQL/Qdrant）；它验证的是切分/映射契约本身。
 * 用冻结语料（corpus-manifest hash 已校验）播种，因此“不可定位”会直接暴露成失败，而不是少算分母。
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s3-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=memory", "agent.storage.memory=memory",
        "agent.security.api-key=s3-mapping-key", "spring.jpa.hibernate.ddl-auto=create-drop",
        "agent.kb.chunking=structural", "agent.kb.retrieval.mode=bm25",
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S3StructuralMappingTest {

    private static final Path DATA_DIR = Path.of("docs", "kbqa-optimization-v1", "data");

    @Autowired KnowledgeBaseService kb;
    @Autowired ChunkRepository chunkRepo;

    @Test
    void structuralChunksResolveToOriginalTextAndQrelsEvidence() throws Exception {
        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        ChunkEvidenceMatcher matcher = new ChunkEvidenceMatcher(dataset.docPaths());
        ProtocolEvalRunner runner = new ProtocolEvalRunner(kb, dataset, matcher, new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces seeded = runner.seedSpaces();

        int checkedChunks = 0;
        int headingChunks = 0;
        for (ProtocolEvalRunner.SeededDoc doc : seeded.docs().values()) {
            for (Chunk chunk : chunkRepo.findByVersionId(doc.versionId())) {
                assertNotNull(chunk.getCharStart(), "结构切分的 chunk 必须带原文区间");
                assertNotNull(chunk.getCharEnd());
                assertTrue(matcher.aligned(doc.docKey(), chunk.getCharStart(), chunk.getCharEnd(), chunk.getContent()),
                        doc.docKey() + " chunk " + chunk.getChunkIndex() + " 与原文区间不一致");
                assertEquals(sha256(chunk.getContent()), chunk.getContentHash(),
                        "内容 hash 必须可由 chunk 原文复算");
                if (chunk.getHeading() != null && !chunk.getHeading().isBlank()) {
                    headingChunks++;
                }
                checkedChunks++;
            }
        }
        assertTrue(checkedChunks >= 20, "冻结语料应产生足够多的结构 chunk，实际 " + checkedChunks);
        assertTrue(headingChunks > 0, "结构切分必须保留标题路径");

        // 每条冻结证据都必须能在对应文档的某个 chunk 里被定位（重叠率 ≥ 0.5）
        Map<String, Integer> unlocatable = new LinkedHashMap<>();
        for (ProtocolEvidence evidence : dataset.evidence().values()) {
            ProtocolEvalRunner.SeededDoc doc = seeded.docs().get(evidence.docKey());
            assertNotNull(doc, "证据所属文档未播种: " + evidence.docKey());
            boolean located = chunkRepo.findByVersionId(doc.versionId()).stream()
                    .anyMatch(chunk -> chunk.getCharStart() != null
                            && matcher.overlapRatio(doc.docKey(), chunk.getCharStart(), chunk.getCharEnd(), evidence)
                            >= ChunkEvidenceMatcher.MIN_OVERLAP_RATIO);
            if (!located) {
                unlocatable.put(evidence.evidenceId(), 1);
            }
        }
        assertTrue(unlocatable.isEmpty(), "以下证据无法在结构 chunk 中定位: " + unlocatable.keySet());
    }

    @Test
    void bm25ChannelReturnsActiveVersionChunksWithOwnScore() throws Exception {
        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        ChunkEvidenceMatcher matcher = new ChunkEvidenceMatcher(dataset.docPaths());
        ProtocolEvalRunner runner = new ProtocolEvalRunner(kb, dataset, matcher, new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces seeded = runner.seedSpaces();
        String travelSpace = seeded.spaceIds().get("travel");

        List<RetrievedChunk> hits = kb.retrieve(travelSpace, "出发前 60 小时 平台服务费", 5, "bm25");
        assertFalse(hits.isEmpty(), "BM25 通道必须能返回候选");
        assertTrue(hits.stream().allMatch(hit -> RetrievedChunk.SOURCE_BM25.equals(hit.source())));
        assertTrue(hits.stream().allMatch(hit -> hit.bm25Score() != null && hit.vectorScore() == null));
        assertTrue(hits.stream().allMatch(hit -> travelSpace.equals(hit.chunk().getSpaceId())));
        // 候选必须来自当前活动版本（历史版本不得进入）
        for (RetrievedChunk hit : hits) {
            var active = kb.getActiveVersion(hit.chunk().getDocumentId());
            assertEquals(active.getId(), hit.chunk().getVersionId());
        }
    }

    private static String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }
}
