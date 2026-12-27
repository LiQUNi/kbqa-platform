package com.kbqa.kb;

import com.kbqa.config.VectorStoreConfig;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * S2 版本状态机（H2 + 内存向量库）：验证编排与状态语义。
 * 真实 MySQL/Qdrant 的并发、故障注入与恢复证据见 {@code S2RealComponentsIT}。
 */
@SpringBootTest(properties = {
        "spring.config.import=", "spring.ai.openai.api-key=s2-fake", "spring.ai.openai.base-url=http://127.0.0.1:1",
        "agent.storage.vector-store=memory", "agent.storage.memory=memory",
        "agent.security.api-key=s2-state-key", "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S2VersionStateMachineTest {

    @Autowired KnowledgeBaseService kb;
    @Autowired KnowledgeSpaceRepository spaces;
    @Autowired DocumentRepository docs;
    @Autowired DocumentVersionRepository versions;
    @Autowired ChunkRepository chunks;
    @Autowired PermissionService permissions;
    @Autowired VersionActivationService activation;
    @Autowired VersionIntentCreator intentCreator;
    @Autowired IndexJobService jobs;
    @Autowired IndexReconciler reconciler;
    @Autowired IndexRecoveryRunner recovery;
    @Autowired VersionStateBackfill backfill;
    @Autowired VectorStoreConfig.InMemoryVectorStore vectorStore;

    MockMultipartFile file(String name, String content) {
        return new MockMultipartFile("file", name, "text/plain", content.getBytes(StandardCharsets.UTF_8));
    }

    String newSpace() {
        String space = kb.createSpace("s2-state-" + UUID.randomUUID(), "synthetic", "team", null).getId();
        permissions.addMember(space, "owner", "admin");
        return space;
    }

    @Test
    void uploadActivatesOnlyAfterIndexVerificationAndBumpsGeneration() throws Exception {
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("state.txt", "合成政策 第一版 退改 规则"));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        assertEquals(VersionStatus.INDEXED, v1.getParseStatus());
        assertEquals(1, v1.getGeneration());
        assertEquals(v1.getId(), docs.findById(doc.getId()).orElseThrow().getActiveVersionId());
        assertEquals(1, chunks.findByVersionId(v1.getId()).stream().filter(Chunk::isEnabled).count());

        kb.uploadDocument(space, file("state.txt", "合成政策 第二版 退改 规则 变更"));
        Document reloaded = docs.findById(doc.getId()).orElseThrow();
        DocumentVersion v2 = kb.getActiveVersion(doc.getId());
        assertEquals(2, v2.getVersionNo());
        assertEquals(2, reloaded.getActiveGeneration());
        assertEquals(1, versions.countByDocumentIdAndActiveTrue(doc.getId()));
        assertEquals(0, chunks.findByVersionId(v1.getId()).stream().filter(Chunk::isEnabled).count());
        assertTrue(kb.searchChunks(space, "合成政策", 5).stream()
                .allMatch(chunk -> v2.getId().equals(chunk.getVersionId())));
    }

    @Test
    void staleWorkerCannotOverrideNewerGeneration() throws Exception {
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("stale.txt", "合成政策 V1 内容"));
        String v1 = kb.getActiveVersion(doc.getId()).getId();
        kb.uploadDocument(space, file("stale.txt", "合成政策 V2 内容"));
        String v2 = kb.getActiveVersion(doc.getId()).getId();

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> activation.activate(doc.getId(), v1, 1L, null));
        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertTrue(String.valueOf(error.getReason()).contains("SUPERSEDED"));
        assertEquals(v2, kb.getActiveVersion(doc.getId()).getId());
    }

    @Test
    void rollbackRepairsMissingIndexBeforeSwitching() throws Exception {
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("rollback.txt", "合成政策 回滚 第一版"));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        kb.uploadDocument(space, file("rollback.txt", "合成政策 回滚 第二版"));
        long generationBefore = docs.findById(doc.getId()).orElseThrow().getActiveGeneration();

        // 模拟索引缺失：删掉目标版本的一条向量
        for (Chunk chunk : chunks.findByVersionId(v1.getId())) {
            vectorStore.delete(new Filter.Expression(Filter.ExpressionType.EQ,
                    new Filter.Key("chunk_id"), new Filter.Value(chunk.getId())));
        }
        assertTrue(vectorStore.snapshot().stream()
                .noneMatch(d -> v1.getId().equals(d.getMetadata().get("version_id"))));

        DocumentVersion rolledBack = kb.rollbackToVersion(doc.getId(), 1);
        assertEquals(v1.getId(), rolledBack.getId());
        assertEquals(generationBefore + 1, rolledBack.getGeneration());
        assertEquals(chunks.findByVersionId(v1.getId()).size(),
                vectorStore.snapshot().stream().filter(d -> v1.getId().equals(d.getMetadata().get("version_id"))).count());
        assertTrue(kb.searchChunks(space, "合成政策", 5).stream()
                .allMatch(chunk -> v1.getId().equals(chunk.getVersionId())));
    }

    @Test
    void reconcileDetectsMissingThenRepairsIdempotently() throws Exception {
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("reconcile.txt", "合成政策 对账 内容 用于核对"));
        DocumentVersion v1 = kb.getActiveVersion(doc.getId());
        List<Chunk> versionChunks = chunks.findByVersionId(v1.getId());
        int expected = versionChunks.size();
        vectorStore.delete(new Filter.Expression(Filter.ExpressionType.EQ,
                new Filter.Key("chunk_id"), new Filter.Value(versionChunks.get(0).getId())));

        IndexReconciler.Report dry = reconciler.reconcile(space, true);
        assertEquals(1, dry.versions().size());
        assertEquals(1, dry.versions().get(0).missing().size());
        assertEquals(expected - 1, vectorStore.snapshot().stream()
                .filter(d -> v1.getId().equals(d.getMetadata().get("version_id"))).count(),
                "dryRun 不得改动索引");

        IndexReconciler.Report repair = reconciler.reconcile(space, false);
        assertFalse(repair.versions().get(0).repaired().isEmpty(), "非 dryRun 必须实际修复缺失向量");
        assertTrue(repair.versions().get(0).unresolved().isEmpty());
        assertEquals(expected, vectorStore.snapshot().stream()
                .filter(d -> v1.getId().equals(d.getMetadata().get("version_id"))).count());

        IndexReconciler.Report second = reconciler.reconcile(space, false);
        assertTrue(second.versions().get(0).missing().isEmpty());
        assertTrue(second.versions().get(0).orphan().isEmpty());
        assertEquals(expected, vectorStore.snapshot().stream()
                .filter(d -> v1.getId().equals(d.getMetadata().get("version_id"))).count(),
                "二次对账不得产生重复投影");
    }

    @Test
    void idempotentKeyReplayDoesNotCreateSecondVersion() throws Exception {
        String space = newSpace();
        KnowledgeBaseService.UploadOutcome first = kb.upload(space, file("idem.txt", "合成政策 幂等 输入"),
                "job-key-" + UUID.randomUUID());
        KnowledgeBaseService.UploadOutcome replay = kb.upload(space, file("idem.txt", "合成政策 幂等 输入"),
                first.job().getIdempotencyKey());
        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertEquals(1, versions.findByDocumentIdOrderByVersionNoDesc(first.document().getId()).size());
        assertEquals(first.version().getId(), replay.version().getId());
    }

    @Test
    void backfillMapsLegacyReadyToUnverifiedAndFailsClosed() throws Exception {
        String space = newSpace();
        Document legacy = new Document(space, "legacy-" + UUID.randomUUID() + ".txt", "text/plain");
        legacy.setStatus("ready");
        final Document legacyDoc = docs.save(legacy);
        DocumentVersion draft = new DocumentVersion(legacyDoc.getId(), space, 1);
        draft.setParseStatus("ready");
        draft.setActive(true);
        draft.setChunkCount(1);
        final DocumentVersion legacyVersion = versions.save(draft);
        Chunk chunk = new Chunk(legacyVersion.getId(), space, legacyDoc.getId(), "历史内容 未核对", 0);
        chunk.setEnabled(true);
        chunks.save(chunk);

        assertTrue(kb.searchChunks(space, "历史内容", 5).isEmpty(), "历史 ready 不得直接可服务");

        VersionStateBackfill.Report report = backfill.backfill();
        assertTrue(report.mappedStatuses() >= 1);
        assertTrue(report.backfilledPointers() >= 1);
        Document reloaded = docs.findById(legacyDoc.getId()).orElseThrow();
        assertEquals(legacyVersion.getId(), reloaded.getActiveVersionId());
        assertEquals(1L, reloaded.getActiveGeneration());
        assertEquals(VersionStatus.UNVERIFIED, versions.findById(legacyVersion.getId()).orElseThrow().getParseStatus());
        assertTrue(kb.searchChunks(space, "历史内容", 5).isEmpty(), "UNVERIFIED 检索仍按空结果");

        IndexReconciler.Report repaired = reconciler.reconcile(space, false);
        assertTrue(repaired.versions().stream().anyMatch(v -> v.versionId().equals(legacyVersion.getId())));
        assertEquals(VersionStatus.INDEXED, versions.findById(legacyVersion.getId()).orElseThrow().getParseStatus());
        assertFalse(kb.searchChunks(space, "历史内容", 5).isEmpty(), "核对通过后才可服务");
    }

    @Test
    void recoveryResumesInterruptedJobWithoutDoubleActivation() throws Exception {
        String space = newSpace();
        Document doc = kb.uploadDocument(space, file("recover.txt", "合成政策 恢复 基线"));
        long generationBefore = docs.findById(doc.getId()).orElseThrow().getActiveGeneration();

        IndexJob job = jobs.create(space, doc.getId(), "hash-" + UUID.randomUUID(), null);
        VersionIntentCreator.Prepared prepared = intentCreator.prepare(space, "recover.txt", "text/plain",
                "合成政策 恢复 目标 内容", "content-hash", job.getId());
        jobs.bindVersion(job.getId(), doc.getId(), prepared.version().getId());
        // 模拟进程在“写完 chunk、尚未写索引/激活”时退出：job 停在 RUNNING，版本停在 EMBEDDING
        assertEquals(VersionStatus.EMBEDDING, versions.findById(prepared.version().getId()).orElseThrow().getParseStatus());

        IndexRecoveryRunner.RecoveryReport report = recovery.recover();
        assertTrue(report.resumed().stream().anyMatch(row -> job.getId().equals(row.get("jobId"))));
        DocumentVersion resumed = versions.findById(prepared.version().getId()).orElseThrow();
        assertEquals(VersionStatus.INDEXED, resumed.getParseStatus());
        assertEquals(generationBefore + 1, docs.findById(doc.getId()).orElseThrow().getActiveGeneration());
        assertTrue(jobs.nonTerminalJobs().stream().noneMatch(remaining -> job.getId().equals(remaining.getId())),
                "恢复后任务必须进入终态");

        IndexRecoveryRunner.RecoveryReport second = recovery.recover();
        assertTrue(second.resumed().isEmpty());
        assertEquals(generationBefore + 1, docs.findById(doc.getId()).orElseThrow().getActiveGeneration(),
                "二次恢复不得重复激活");
    }
}
