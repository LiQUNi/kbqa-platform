package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/**
 * 最终上下文资格（S2 冻结不变量，S3 双路共用）。
 *
 * <p>chunk 启用 + 空间/文档归属一致 + 文档活动指针指向该版本 + 唯一 active 镜像 +
 * 版本 INDEXED 且空间一致。任何一项不满足就丢弃（fail-closed，不扩大到其它版本/空间）。
 * dense、bm25、hybrid 都必须过这同一道门，降级路径不能绕开它。
 */
@Component
public class ChunkEligibility {

    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;

    public ChunkEligibility(DocumentRepository docRepo, DocumentVersionRepository versionRepo) {
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
    }

    public boolean isCurrent(Chunk chunk, String spaceId) {
        return isCurrent(chunk, spaceId, new HashMap<>());
    }

    public boolean isCurrent(Chunk chunk, String spaceId, Map<String, Boolean> documentCache) {
        if (chunk == null || !chunk.isEnabled() || !spaceId.equals(chunk.getSpaceId())) return false;
        Document document = docRepo.findById(chunk.getDocumentId()).orElse(null);
        if (document == null || !spaceId.equals(document.getSpaceId())) return false;
        if (!chunk.getVersionId().equals(document.getActiveVersionId())) return false;
        Boolean singleActive = documentCache.computeIfAbsent(document.getId(),
                id -> versionRepo.countByDocumentIdAndActiveTrue(id) == 1);
        if (!Boolean.TRUE.equals(singleActive)) return false;
        return versionRepo.findById(chunk.getVersionId())
                .filter(version -> version.isActive()
                        && VersionStatus.isIndexed(version.getParseStatus())
                        && spaceId.equals(version.getSpaceId())
                        && chunk.getDocumentId().equals(version.getDocumentId()))
                .isPresent();
    }
}
