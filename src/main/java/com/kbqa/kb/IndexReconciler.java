package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

/**
 * 索引对账：只读写派生投影（向量索引），不改变文档/版本/授权事实。
 *
 * <p>四类差集：missing（DB 有、索引无）、orphan（索引有、DB 无）、duplicate（同一版本索引点数多于去重 ID 数）、
 * contentMismatch（DB chunk 内容指纹与版本记录的 index_hash 不一致）。重复运行是幂等的：
 * 修复只用“按稳定 ID upsert / 按 ID 删除”。
 */
@Service
public class IndexReconciler {

    private static final Logger log = LoggerFactory.getLogger(IndexReconciler.class);

    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final ChunkRepository chunkRepo;
    private final VersionIndexStore indexStore;
    private final VersionIntentCreator intentCreator;

    public IndexReconciler(DocumentRepository docRepo,
                           DocumentVersionRepository versionRepo,
                           ChunkRepository chunkRepo,
                           VersionIndexStore indexStore,
                           VersionIntentCreator intentCreator) {
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.chunkRepo = chunkRepo;
        this.indexStore = indexStore;
        this.intentCreator = intentCreator;
    }

    public record VersionReport(String documentId, int versionNo, String versionId, String status,
                               String verification, int expectedChunks, int indexedIds, long rawPoints,
                               List<String> missing, List<String> orphan, boolean contentMismatch,
                               List<String> repaired, List<String> unresolved) {
    }

    public record Report(String spaceId, boolean dryRun, String at, List<VersionReport> versions,
                         List<String> anomalies, List<String> spaceOrphans, List<String> spaceOrphansRemoved) {
        public long unresolvedCount() {
            return versions.stream().mapToLong(v -> v.unresolved().size()).sum();
        }
    }

    public Report reconcile(String spaceId, boolean dryRun) {
        List<VersionReport> reports = new ArrayList<>();
        List<String> anomalies = new ArrayList<>();
        for (Document document : docRepo.findBySpaceId(spaceId)) {
            if (document.getActiveVersionId() == null) {
                anomalies.add("document " + document.getId() + " 没有活动版本指针（不猜、不补造）");
            } else if (versionRepo.findById(document.getActiveVersionId()).isEmpty()) {
                anomalies.add("document " + document.getId() + " 的活动指针指向不存在的版本");
            }
            for (DocumentVersion version : versionRepo.findByDocumentIdOrderByVersionNoDesc(document.getId())) {
                if (VersionStatus.FAILED.equals(version.getParseStatus())) {
                    // 失败版本的索引是残留投影：可清理，但绝不删除 DB 行（事实 owner 是 DB）
                    long stale = indexStore.rawCount(version.getId());
                    if (stale > 0 && !dryRun) {
                        indexStore.deleteVersion(version.getId());
                        anomalies.add("已清理失败版本 " + version.getVersionNo() + " 的残留向量");
                    } else if (stale > 0) {
                        anomalies.add("失败版本 " + version.getVersionNo() + " 仍有残留向量，待清理");
                    }
                    continue;
                }
                if (!VersionStatus.isIndexed(version.getParseStatus())
                        && !VersionStatus.UNVERIFIED.equals(version.getParseStatus())) {
                    continue;
                }
                reports.add(reconcileVersion(version, dryRun));
            }
        }
        // 空间级孤儿：索引里有、但 DB 里不存在的 chunk（例如失败版本丢确认、旧 collection 残留）
        List<String> orphans = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        Set<String> dbChunkIds = new HashSet<>();
        chunkRepo.findBySpaceId(spaceId).forEach(chunk -> dbChunkIds.add(chunk.getId()));
        indexStore.idsOfSpace(spaceId).ifPresent(indexIds -> {
            for (String id : indexIds) {
                if (!dbChunkIds.contains(id)) orphans.add(id);
            }
        });
        if (!orphans.isEmpty()) {
            if (dryRun) {
                anomalies.add("空间内发现 " + orphans.size() + " 条孤儿向量（dryRun 未删除）");
            } else {
                indexStore.deleteIds(orphans);
                removed.addAll(orphans);
                anomalies.add("已删除 " + orphans.size() + " 条孤儿向量");
            }
        }
        Report report = new Report(spaceId, dryRun, Instant.now().toString(), reports, anomalies, orphans, removed);
        log.info("对账完成：space={} dryRun={} 版本数={} 未修复={} 空间孤儿={}", spaceId, dryRun, reports.size(),
                report.unresolvedCount(), orphans.size());
        return report;
    }

    private VersionReport reconcileVersion(DocumentVersion version, boolean dryRun) {
        List<Chunk> chunks = chunkRepo.findByVersionId(version.getId());
        List<String> repaired = new ArrayList<>();
        List<String> unresolved = new ArrayList<>();
        boolean contentMismatch = version.getIndexHash() != null
                && !version.getIndexHash().equals(VersionIntentCreator.indexHash(chunks));
        if (contentMismatch) {
            unresolved.add("index_hash 与 DB chunk 内容不一致（需要重新上传或人工裁定，不自动改名）");
        }

        VersionIndexStore.Verification verification = indexStore.verify(version.getId(), chunks);
        long rawPoints = indexStore.rawCount(version.getId());
        List<String> missing = new ArrayList<>(verification.missing());
        List<String> orphan = new ArrayList<>(verification.extra());

        if (!dryRun && !VersionIndexStore.RESULT_ACK_ONLY.equals(verification.result())) {
            if (!missing.isEmpty()) {
                List<Chunk> toRewrite = chunks.stream().filter(c -> missing.contains(c.getId())).toList();
                indexStore.write(toRewrite);
                repaired.add("重写缺失向量 " + toRewrite.size() + " 条");
            }
            if (!orphan.isEmpty()) {
                indexStore.deleteIds(orphan);
                repaired.add("删除孤儿向量 " + orphan.size() + " 条");
            }
            verification = indexStore.verify(version.getId(), chunks);
            rawPoints = indexStore.rawCount(version.getId());
            if (verification.strictOk() && VersionStatus.UNVERIFIED.equals(version.getParseStatus())) {
                intentCreator.markIndexed(version.getId());
                repaired.add("版本状态 UNVERIFIED -> INDEXED");
            }
            if (!verification.strictOk()) {
                unresolved.add("修复后仍不一致：missing=" + verification.missing().size()
                        + " orphan=" + verification.extra().size());
            }
        }
        if (VersionIndexStore.RESULT_STRICT_FAIL.equals(verification.result())) {
            unresolved.add("核对不一致：missing=" + verification.missing().size()
                    + " orphan=" + verification.extra().size());
        }
        long duplicates = rawPoints >= 0 ? rawPoints - verification.actualCount() : -1;
        return new VersionReport(version.getDocumentId(), version.getVersionNo(), version.getId(),
                version.getParseStatus(), verification.result(), verification.expectedCount(),
                verification.actualCount(), rawPoints, missing, orphan, contentMismatch, repaired, unresolved);
    }
}
