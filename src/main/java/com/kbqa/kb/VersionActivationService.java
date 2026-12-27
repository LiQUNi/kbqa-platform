package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.List;

/**
 * 活动版本切换（DB 事务内的 CAS）。
 *
 * <p>线性化点是“锁文档行 + 校验 expectedGeneration + 同一事务内改指针/镜像/generation”：
 * 拿不到期望 generation 的执行者一律退出（旧 worker 不能覆盖较新的切换）。
 */
@Service
public class VersionActivationService {

    private static final Logger log = LoggerFactory.getLogger(VersionActivationService.class);

    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final ChunkRepository chunkRepo;
    private final VersionIndexStore indexStore;

    public VersionActivationService(DocumentRepository docRepo,
                                    DocumentVersionRepository versionRepo,
                                    ChunkRepository chunkRepo,
                                    VersionIndexStore indexStore) {
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.chunkRepo = chunkRepo;
        this.indexStore = indexStore;
    }

    public record Activation(boolean changed, long generation, String versionId) {
    }

    /**
     * @param expectedGeneration 执行者开始工作前读到的 generation；与当前值不同即 CAS 失败
     * @param rollbackFrom       回滚来源版本号；普通上传传 null
     */
    @Transactional
    public Activation activate(String documentId, String versionId, long expectedGeneration, Integer rollbackFrom) {
        Document document = docRepo.findByIdForUpdate(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在"));

        DocumentVersion target = versionRepo.findById(versionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "目标版本不存在"));
        if (!documentId.equals(target.getDocumentId()) || !document.getSpaceId().equals(target.getSpaceId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "版本不属于该文档/空间");
        }
        if (!VersionStatus.isIndexed(target.getParseStatus())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "目标版本未通过索引核对（status=" + target.getParseStatus() + "）");
        }
        List<Chunk> targetChunks = chunkRepo.findByVersionId(versionId);
        if (targetChunks.isEmpty() || targetChunks.size() != target.getChunkCount()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "目标版本 chunk 不完整");
        }
        if (versionId.equals(document.getActiveVersionId())
                && versionRepo.countByDocumentIdAndActiveTrue(documentId) == 1
                && targetChunks.stream().allMatch(Chunk::isEnabled)) {
            return new Activation(false, document.getActiveGeneration(), versionId);
        }
        if (document.getActiveGeneration() != expectedGeneration) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "SUPERSEDED: 期望 generation=" + expectedGeneration + "，当前=" + document.getActiveGeneration());
        }

        long generation = document.getActiveGeneration() + 1;
        document.setActiveVersionId(versionId);
        document.setActiveGeneration(generation);
        document.setStatus("ready");
        docRepo.save(document);

        for (DocumentVersion other : versionRepo.findByDocumentIdOrderByVersionNoDesc(documentId)) {
            if (other.getId().equals(versionId)) continue;
            if (other.isActive()) {
                other.setActive(false);
                versionRepo.save(other);
            }
            List<Chunk> chunks = chunkRepo.findByVersionId(other.getId());
            boolean touched = chunks.stream().anyMatch(Chunk::isEnabled);
            if (touched) {
                chunks.forEach(chunk -> chunk.setEnabled(false));
                chunkRepo.saveAll(chunks);
            }
            // 旧版本向量删除是派生操作：失败只告警，检索仍按 DB 活动版本复核。
            indexStore.deleteVersion(other.getId());
        }

        target.setActive(true);
        target.setGeneration(generation);
        target.setActivatedAt(Instant.now());
        if (rollbackFrom != null) target.setRollbackFromVersion(rollbackFrom);
        versionRepo.save(target);
        targetChunks.forEach(chunk -> chunk.setEnabled(true));
        chunkRepo.saveAll(targetChunks);

        log.info("活动版本切换：document={} version={} generation={}", documentId, versionId, generation);
        return new Activation(true, generation, versionId);
    }
}
