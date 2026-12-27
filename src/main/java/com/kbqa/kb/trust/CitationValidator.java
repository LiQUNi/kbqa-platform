package com.kbqa.kb.trust;

import com.kbqa.kb.ChunkEligibility;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.RetrievedChunk;
import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.repository.ChunkRepository;
import org.springframework.stereotype.Component;

/**
 * 引用校验 L0–L2（D-05）。
 *
 * <ol>
 *   <li>L0 存在性：chunk 存在、空间/文档/版本与检索结果一致；</li>
 *   <li>L1 当前性：复用 {@link ChunkEligibility}（活动版本、唯一 active、INDEXED、chunk 启用）；</li>
 *   <li>L2 权限：请求用户对空间可读（引用详情同一口径）。</li>
 * </ol>
 *
 * <p>失败一律 fail-closed，并返回机器可判的 failureCode；不把“找不到”解释成“没问题”。
 */
@Component
public class CitationValidator {

    private final ChunkRepository chunkRepo;
    private final ChunkEligibility eligibility;
    private final PermissionService permissionService;

    public CitationValidator(ChunkRepository chunkRepo, ChunkEligibility eligibility,
                             PermissionService permissionService) {
        this.chunkRepo = chunkRepo;
        this.eligibility = eligibility;
        this.permissionService = permissionService;
    }

    /** 面向请求用户的完整校验（L0–L2）。 */
    public CitationValidation validateForUser(String spaceId, String userId, RetrievedChunk retrieved) {
        CitationValidation base = validate(spaceId, retrieved);
        if (!base.valid()) {
            return base;
        }
        if (!permissionService.canRead(spaceId, userId)) {
            return CitationValidation.fail(retrieved.chunk().getId(), retrieved.chunk().getVersionId(),
                    AnswerStatus.REASON_PERMISSION_DENIED);
        }
        return base;
    }

    /** 只做 L0–L1（供内部对账/评测使用，不代替入口授权）。 */
    public CitationValidation validate(String spaceId, RetrievedChunk retrieved) {
        Chunk chunk = retrieved == null ? null : retrieved.chunk();
        if (chunk == null || chunk.getId() == null) {
            return CitationValidation.fail(null, null, ClaimEdge.FAIL_CHUNK_NOT_FOUND);
        }
        Chunk stored = chunkRepo.findById(chunk.getId()).orElse(null);
        if (stored == null) {
            return CitationValidation.fail(chunk.getId(), chunk.getVersionId(), ClaimEdge.FAIL_CHUNK_NOT_FOUND);
        }
        if (!spaceId.equals(stored.getSpaceId())
                || !stored.getDocumentId().equals(chunk.getDocumentId())
                || !stored.getVersionId().equals(chunk.getVersionId())) {
            return CitationValidation.fail(stored.getId(), stored.getVersionId(), ClaimEdge.FAIL_SPACE_MISMATCH);
        }
        if (!eligibility.isCurrent(stored, spaceId)) {
            return CitationValidation.fail(stored.getId(), stored.getVersionId(),
                    ClaimEdge.FAIL_VERSION_NOT_CURRENT);
        }
        return CitationValidation.ok(stored.getId(), stored.getVersionId());
    }
}
