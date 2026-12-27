package com.kbqa.kb;

import com.kbqa.audit.SecurityAuditService;
import com.kbqa.kb.entity.*;
import com.kbqa.user.JwtAuthFilter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.*;

@RestController
@RequestMapping("/api/kb")
public class KnowledgeBaseController {

    private final KnowledgeBaseService kbService;
    private final PermissionService permissionService;
    private final SecurityAuditService audit;

    public KnowledgeBaseController(KnowledgeBaseService kbService, PermissionService permissionService,
                                   SecurityAuditService audit) {
        this.kbService = kbService;
        this.permissionService = permissionService;
        this.audit = audit;
    }

    @PostMapping("/spaces")
    public Map<String, Object> createSpace(@RequestBody Map<String, String> request) {
        String userId = currentUserId();
        String name = request.get("name");
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name 不能为空");
        }
        String description = request.getOrDefault("description", "");
        String visibility = request.getOrDefault("visibility", "team");
        String embeddingModel = request.get("embeddingModel");
        KnowledgeSpace space = kbService.createSpace(name, description, visibility, embeddingModel);
        // Creator auto-becomes admin
        permissionService.addMember(space.getId(), userId, "admin");
        return toSpaceMap(space, userId);
    }

    @GetMapping("/spaces")
    public List<Map<String, Object>> listSpaces() {
        String userId = currentUserId();
        return kbService.listSpaces().stream()
                .filter(s -> permissionService.canDiscover(s.getId(), userId))
                .map(s -> toSpaceMap(s, userId))
                .toList();
    }

    @GetMapping("/spaces/{spaceId}")
    public Map<String, Object> getSpace(@PathVariable String spaceId) {
        String userId = currentUserId();
        if (!permissionService.canRead(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该知识空间");
        }
        return toSpaceMap(kbService.getSpace(spaceId), userId);
    }

    @GetMapping("/spaces/{spaceId}/documents")
    public List<Map<String, Object>> listDocuments(@PathVariable String spaceId) {
        String userId = currentUserId();
        if (!permissionService.canRead(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该知识空间");
        }
        return kbService.listDocuments(spaceId).stream().map(this::toDocMap).toList();
    }

    @PostMapping("/spaces/{spaceId}/documents")
    public Map<String, Object> uploadDocument(@PathVariable String spaceId,
                                               @RequestParam("file") MultipartFile file,
                                               @RequestParam(value = "jobId", required = false) String jobId) throws IOException {
        String userId = currentUserId();
        if (!permissionService.canWrite(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权上传文档到该知识空间");
        }
        KnowledgeBaseService.UploadOutcome outcome = kbService.upload(spaceId, file, jobId);
        Map<String, Object> body = toDocMap(outcome.document());
        body.put("jobId", outcome.job() != null ? outcome.job().getId() : null);
        body.put("jobStatus", outcome.job() != null ? outcome.job().getStatus() : null);
        body.put("replayed", outcome.replayed());
        if (outcome.version() != null) {
            body.put("versionId", outcome.version().getId());
            body.put("versionNo", outcome.version().getVersionNo());
            body.put("versionStatus", outcome.version().getParseStatus());
            body.put("generation", outcome.version().getGeneration());
        }
        return body;
    }

    @PostMapping("/spaces/{spaceId}/reconcile")
    public Map<String, Object> reconcile(@PathVariable String spaceId,
                                         @RequestParam(defaultValue = "true") boolean dryRun) {
        String userId = currentUserId();
        if (!permissionService.canAdmin(spaceId, userId)) {
            audit.record("RECONCILE_DOCUMENTS", "SPACE", spaceId, SecurityAuditService.OUTCOME_DENIED, null);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        IndexReconciler.Report report = kbService.reconcile(spaceId, dryRun);
        audit.record("RECONCILE_DOCUMENTS", "SPACE", spaceId, SecurityAuditService.OUTCOME_SUCCESS,
                "dryRun=" + dryRun + ", anomalies=" + report.anomalies().size());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("spaceId", report.spaceId());
        body.put("dryRun", report.dryRun());
        body.put("at", report.at());
        body.put("versions", report.versions());
        body.put("anomalies", report.anomalies());
        body.put("unresolvedCount", report.unresolvedCount());
        return body;
    }

    @GetMapping("/documents/{documentId}/versions")
    public List<Map<String, Object>> getVersions(@PathVariable String documentId) {
        String userId = currentUserId();
        String spaceId = requireDocumentSpaceReadable(documentId, userId);
        return kbService.getDocumentVersions(documentId).stream().map(this::toVersionMap).toList();
    }

    @GetMapping("/documents/{documentId}/versions/active")
    public Map<String, Object> getActiveVersion(@PathVariable String documentId) {
        String userId = currentUserId();
        requireDocumentSpaceReadable(documentId, userId);
        return toVersionMap(kbService.getActiveVersion(documentId));
    }

    @PostMapping("/documents/{documentId}/rollback/{versionNo}")
    public Map<String, Object> rollback(@PathVariable String documentId,
                                         @PathVariable int versionNo) {
        String userId = currentUserId();
        String spaceId = kbService.findDocumentSpaceId(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该文档"));
        if (!permissionService.canWrite(spaceId, userId)) {
            audit.record("ROLLBACK_VERSION", "DOCUMENT", documentId, SecurityAuditService.OUTCOME_DENIED,
                    "versionNo=" + versionNo + ", spaceId=" + spaceId);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权回滚文档");
        }
        DocumentVersion rolledBack = kbService.rollbackToVersion(documentId, versionNo);
        audit.record("ROLLBACK_VERSION", "DOCUMENT", documentId, SecurityAuditService.OUTCOME_SUCCESS,
                "versionNo=" + versionNo + ", spaceId=" + spaceId);
        return toVersionMap(rolledBack);
    }

    /**
     * D-06-2：文档不存在与无权限返回同一个 403，避免用 documentId 枚举存在性。
     */
    private String requireDocumentSpaceReadable(String documentId, String userId) {
        String spaceId = kbService.findDocumentSpaceId(documentId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该文档"));
        if (!permissionService.canRead(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该文档");
        }
        return spaceId;
    }

    @GetMapping("/spaces/{spaceId}/search")
    public List<Map<String, Object>> search(@PathVariable String spaceId,
                                            @RequestParam String query,
                                            @RequestParam(defaultValue = "5") int topK,
                                            @RequestParam(required = false) String mode,
                                            @RequestParam(required = false) String rerank) {
        String userId = currentUserId();
        if (!permissionService.canRead(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权检索该知识空间");
        }
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        String effectiveMode = mode == null || mode.isBlank() ? kbService.retrievalMode() : mode;
        String effectiveRerank = rerank == null || rerank.isBlank() ? kbService.rerankMode() : rerank;
        String strategy = "local".equalsIgnoreCase(effectiveRerank)
                ? effectiveMode + "+rerank" : effectiveMode;
        return kbService.retrieve(spaceId, query, topK, effectiveMode, effectiveRerank).stream()
                .map(result -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    var c = result.chunk();
                    m.put("chunkId", c.getId());
                    m.put("documentId", c.getDocumentId());
                    m.put("versionId", c.getVersionId());
                    m.put("content", c.getContent());
                    m.put("chunkIndex", c.getChunkIndex());
                    m.put("heading", c.getHeading());
                    m.put("pageNumber", c.getPageNumber());
                    m.put("charStart", c.getCharStart());
                    m.put("charEnd", c.getCharEnd());
                    // 分数分列：缺失为 null，不把词项分写成向量分，也不把任一路分当答案概率
                    m.put("score", result.primaryScore());
                    m.put("scoreSource", result.scoreSource());
                    m.put("vectorScore", result.vectorScore());
                    m.put("lexicalScore", result.lexicalScore());
                    m.put("bm25Score", result.bm25Score());
                    m.put("rrfRank", result.rrfRank());
                    m.put("rerankScore", result.rerankScore());
                    m.put("strategy", strategy);
                    return m;
                })
                .toList();
    }

    @PostMapping("/spaces/{spaceId}/members")
    public Map<String, Object> addMember(@PathVariable String spaceId,
                                         @RequestBody Map<String, String> request) {
        String userId = currentUserId();
        if (!permissionService.canAdmin(spaceId, userId)) {
            audit.record("ADD_MEMBER", "SPACE", spaceId, SecurityAuditService.OUTCOME_DENIED,
                    "target=" + request.get("userId"));
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        String newUserId = request.get("userId");
        String role = request.getOrDefault("role", "reader");
        if (newUserId == null || newUserId.isBlank()) {
            throw new IllegalArgumentException("userId 不能为空");
        }
        var member = permissionService.addMember(spaceId, newUserId, role);
        audit.record("ADD_MEMBER", "SPACE", spaceId, SecurityAuditService.OUTCOME_SUCCESS,
                "target=" + newUserId + ", role=" + role);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", member.getId());
        m.put("spaceId", member.getSpaceId());
        m.put("userId", member.getUserId());
        m.put("role", member.getRole());
        return m;
    }

    @DeleteMapping("/spaces/{spaceId}/members/{userId}")
    public Map<String, String> removeMember(@PathVariable String spaceId,
                                            @PathVariable String userId) {
        String currentUserId = currentUserId();
        if (!permissionService.canAdmin(spaceId, currentUserId)) {
            audit.record("REMOVE_MEMBER", "SPACE", spaceId, SecurityAuditService.OUTCOME_DENIED,
                    "target=" + userId);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "需要管理员权限");
        }
        permissionService.removeMember(spaceId, userId);
        audit.record("REMOVE_MEMBER", "SPACE", spaceId, SecurityAuditService.OUTCOME_SUCCESS,
                "target=" + userId);
        return Map.of("status", "removed");
    }

    @GetMapping("/spaces/{spaceId}/members")
    public List<Map<String, Object>> listMembers(@PathVariable String spaceId) {
        String userId = currentUserId();
        if (!permissionService.canRead(spaceId, userId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该知识空间");
        }
        // D-06-3：denied 成员条目只对管理员可见
        boolean admin = permissionService.canAdmin(spaceId, userId);
        return permissionService.listMembers(spaceId).stream()
                .filter(m -> admin || !"denied".equals(m.getRole()))
                .map(m -> {
                    Map<String, Object> member = new LinkedHashMap<>();
                    member.put("id", m.getId());
                    member.put("spaceId", m.getSpaceId());
                    member.put("userId", m.getUserId());
                    member.put("role", m.getRole());
                    member.put("createdAt", m.getCreatedAt() != null ? m.getCreatedAt().toString() : null);
                    return member;
                })
                .toList();
    }

    private String currentUserId() {
        String userId = JwtAuthFilter.getCurrentUserId();
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        }
        return userId;
    }

    private Map<String, Object> toSpaceMap(KnowledgeSpace s, String userId) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", s.getId());
        m.put("name", s.getName());
        m.put("description", s.getDescription());
        m.put("visibility", s.getVisibility());
        m.put("defaultPermission", s.getDefaultPermission());
        m.put("embeddingModel", s.getEmbeddingModel());
        m.put("createdAt", s.getCreatedAt() != null ? s.getCreatedAt().toString() : null);
        m.put("canRead", permissionService.canRead(s.getId(), userId));
        m.put("canWrite", permissionService.canWrite(s.getId(), userId));
        m.put("canAdmin", permissionService.canAdmin(s.getId(), userId));
        return m;
    }

    private Map<String, Object> toDocMap(Document d) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", d.getId());
        m.put("spaceId", d.getSpaceId());
        m.put("filename", d.getFilename());
        m.put("mimeType", d.getMimeType());
        m.put("status", d.getStatus());
        m.put("creatorId", d.getCreatorId());
        m.put("createdAt", d.getCreatedAt() != null ? d.getCreatedAt().toString() : null);
        List<DocumentVersion> versions = kbService.getDocumentVersions(d.getId());
        DocumentVersion activeVersion = versions.stream().filter(DocumentVersion::isActive).findFirst().orElse(null);
        m.put("activeVersionNo", activeVersion != null ? activeVersion.getVersionNo() : null);
        m.put("versionCount", versions.size());
        return m;
    }

    private Map<String, Object> toVersionMap(DocumentVersion v) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", v.getId());
        m.put("documentId", v.getDocumentId());
        m.put("versionNo", v.getVersionNo());
        m.put("contentHash", v.getContentHash());
        m.put("parseStatus", v.getParseStatus());
        m.put("status", v.getParseStatus());
        m.put("active", v.isActive());
        m.put("generation", v.getGeneration());
        m.put("chunkCount", v.getChunkCount());
        m.put("indexHash", v.getIndexHash());
        m.put("indexJobId", v.getIndexJobId());
        m.put("rollbackFromVersion", v.getRollbackFromVersion());
        m.put("activatedAt", v.getActivatedAt() != null ? v.getActivatedAt().toString() : null);
        m.put("createdAt", v.getCreatedAt() != null ? v.getCreatedAt().toString() : null);
        return m;
    }
}
