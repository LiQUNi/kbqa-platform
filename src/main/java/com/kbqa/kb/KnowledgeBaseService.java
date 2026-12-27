package com.kbqa.kb;

import com.kbqa.gateway.SemanticCache;
import com.kbqa.kb.entity.*;
import com.kbqa.kb.repository.*;
import com.kbqa.kb.retrieval.Bm25Retriever;
import com.kbqa.kb.retrieval.Reranker;
import com.kbqa.kb.retrieval.RrfFusion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.reader.pdf.PagePdfDocumentReader;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/**
 * 知识库入库/回滚/检索。
 *
 * <p>S2 起，活动版本是 DB 里的显式指针 + generation，索引是派生数据：先落意图、再写索引并核对、
 * 最后 CAS 激活。任何一步失败都不改变当前活动版本（D-03 冻结见
 * {@code docs/kbqa-optimization-v1/stages/s2-version-consistency/design/document-version-state-machine.md}）。
 */
@Service
public class KnowledgeBaseService {

    private static final Logger log = LoggerFactory.getLogger(KnowledgeBaseService.class);
    private static final long MAX_FILE_SIZE = 10 * 1024 * 1024;
    private static final double MIN_SEARCH_SCORE = 0.0001;
    private static final int ACTIVATION_ATTEMPTS = 3;
    /** 融合/重排候选池（D-04 冻结：dense 20、bm25 20）。 */
    private static final int CANDIDATE_POOL = 20;

    private final KnowledgeSpaceRepository spaceRepo;
    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final ChunkRepository chunkRepo;
    private final VectorStore vectorStore;
    private final VersionIndexStore indexStore;
    private final IndexJobService jobs;
    private final VersionIntentCreator intentCreator;
    private final VersionActivationService activation;
    private final IndexReconciler reconciler;
    private final KnowledgeScopeService scopeService;
    private final ObjectProvider<SemanticCache> cacheProvider;
    private final ChunkEligibility eligibility;
    private final Bm25Retriever bm25Retriever;
    private final Reranker reranker;
    private final String retrievalMode;
    private final String rerankMode;

    public KnowledgeBaseService(KnowledgeSpaceRepository spaceRepo,
                                DocumentRepository docRepo,
                                DocumentVersionRepository versionRepo,
                                ChunkRepository chunkRepo,
                                VectorStore vectorStore,
                                VersionIndexStore indexStore,
                                IndexJobService jobs,
                                VersionIntentCreator intentCreator,
                                VersionActivationService activation,
                                IndexReconciler reconciler,
                                KnowledgeScopeService scopeService,
                                ObjectProvider<SemanticCache> cacheProvider,
                                ChunkEligibility eligibility,
                                Bm25Retriever bm25Retriever,
                                Reranker reranker,
                                @Value("${agent.kb.retrieval.mode:dense}") String retrievalMode,
                                @Value("${agent.kb.retrieval.rerank:off}") String rerankMode) {
        this.spaceRepo = spaceRepo;
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.chunkRepo = chunkRepo;
        this.vectorStore = vectorStore;
        this.indexStore = indexStore;
        this.jobs = jobs;
        this.intentCreator = intentCreator;
        this.activation = activation;
        this.reconciler = reconciler;
        this.scopeService = scopeService;
        this.cacheProvider = cacheProvider;
        this.eligibility = eligibility;
        this.bm25Retriever = bm25Retriever;
        this.reranker = reranker;
        this.retrievalMode = normalizeMode(retrievalMode);
        this.rerankMode = normalizeRerank(rerankMode);
    }

    /** 冻结可选值：dense | bm25 | hybrid；其它值启动即失败，不静默退化。 */
    public static String normalizeMode(String mode) {
        String normalized = mode == null ? "dense" : mode.trim().toLowerCase();
        if (!"dense".equals(normalized) && !"bm25".equals(normalized) && !"hybrid".equals(normalized)) {
            throw new IllegalStateException("未知检索模式 agent.kb.retrieval.mode=" + mode + "（可选 dense|bm25|hybrid）");
        }
        return normalized;
    }

    /** 冻结可选值：off | local；其它值启动即失败（不把错误配置悄悄解释成关闭）。 */
    public static String normalizeRerank(String rerank) {
        String normalized = rerank == null ? "off" : rerank.trim().toLowerCase();
        if (!"off".equals(normalized) && !"local".equals(normalized)) {
            throw new IllegalStateException("未知重排配置 agent.kb.retrieval.rerank=" + rerank + "（可选 off|local）");
        }
        return normalized;
    }

    public String retrievalMode() {
        return retrievalMode;
    }

    public String rerankMode() {
        return rerankMode;
    }

    // ------------------------------------------------------------------ 空间

    public KnowledgeSpace createSpace(String name, String description, String visibility, String embeddingModel) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("空间名称不能为空");
        }
        KnowledgeSpace space = new KnowledgeSpace(name, description);
        if (visibility != null) space.setVisibility(visibility);
        if (embeddingModel != null) space.setEmbeddingModel(embeddingModel);
        return spaceRepo.save(space);
    }

    public List<KnowledgeSpace> listSpaces() {
        return spaceRepo.findAll();
    }

    public KnowledgeSpace getSpace(String spaceId) {
        return spaceRepo.findById(spaceId)
                .orElseThrow(() -> new IllegalArgumentException("知识空间不存在: " + spaceId));
    }

    public List<Document> listDocuments(String spaceId) {
        return docRepo.findBySpaceId(spaceId);
    }

    // ------------------------------------------------------------------ 入库

    public record UploadOutcome(Document document, DocumentVersion version, IndexJob job, boolean replayed) {
    }

    public Document uploadDocument(String spaceId, MultipartFile file) throws IOException {
        return upload(spaceId, file, null).document();
    }

    /**
     * 幂等入库：相同 {@code idempotencyKey} + 相同输入返回同一结果；不同输入 409。
     */
    public UploadOutcome upload(String spaceId, MultipartFile file, String idempotencyKey) throws IOException {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("文件不能为空");
        }
        if (file.getSize() > MAX_FILE_SIZE) {
            throw new IllegalArgumentException("文件过大 (上限 " + (MAX_FILE_SIZE / 1024 / 1024) + "MB)");
        }
        String filename = file.getOriginalFilename();
        String mimeType = file.getContentType();
        ExtractedText extracted = extract(file, filename);
        String content = extracted.text();
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("无法从文件中提取文本内容");
        }
        byte[] bytes = file.getBytes();
        String inputHash = sha256Hex(filename + "\n" + mimeType + "\n" + sha256Hex(new String(bytes, StandardCharsets.ISO_8859_1)));

        Optional<IndexJob> existing = jobs.findByIdempotencyKey(idempotencyKey);
        if (existing.isPresent()) {
            IndexJob job = existing.get();
            if (!job.getInputHash().equals(inputHash)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "同一幂等键已用于不同输入");
            }
            if (!IndexJob.SUCCEEDED.equals(job.getStatus())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "同一幂等键的任务尚未成功（status=" + job.getStatus() + "）");
            }
            Document document = docRepo.findById(job.getDocumentId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "重放任务缺少文档"));
            DocumentVersion version = job.getVersionId() == null ? null
                    : versionRepo.findById(job.getVersionId()).orElse(null);
            log.info("幂等重放：job={} document={}", job.getId(), document.getId());
            return new UploadOutcome(document, version, job, true);
        }

        IndexJob job = jobs.create(spaceId, null, inputHash, idempotencyKey);
        VersionIntentCreator.Prepared prepared;
        try {
            prepared = intentCreator.prepare(spaceId, filename, mimeType, extracted, sha256Hex(content), job.getId());
        } catch (RuntimeException e) {
            jobs.markFailed(job.getId(), "INTENT_FAILED:" + e.getClass().getSimpleName());
            throw e;
        }
        jobs.bindVersion(job.getId(), prepared.document().getId(), prepared.version().getId());

        try {
            indexAndVerify(prepared.version(), prepared.chunks());
            activateWithRetry(prepared.document().getId(), prepared.version().getId(), null);
            jobs.markSucceeded(job.getId());
        } catch (RuntimeException e) {
            String reason = e instanceof ResponseStatusException status
                    ? status.getStatusCode().value() + ":" + status.getReason()
                    : e.getClass().getSimpleName();
            jobs.markFailed(job.getId(), reason);
            try {
                intentCreator.markFailed(prepared.document().getId(), prepared.version().getId(), reason);
            } catch (RuntimeException nested) {
                log.warn("标记版本失败状态时出错：{}", nested.getClass().getSimpleName());
            }
            evictSpaceCache(spaceId);
            throw e;
        }
        evictSpaceCache(spaceId);
        Document document = docRepo.findById(prepared.document().getId()).orElse(prepared.document());
        DocumentVersion version = versionRepo.findById(prepared.version().getId()).orElse(prepared.version());
        log.info("入库完成：document={} version={} chunks={} status={}",
                document.getId(), version.getVersionNo(), prepared.chunks().size(), version.getParseStatus());
        return new UploadOutcome(document, version, job, false);
    }

    private void indexAndVerify(DocumentVersion version, List<Chunk> chunks) {
        indexStore.write(chunks);
        VersionIndexStore.Verification verification = indexStore.verify(version.getId(), chunks);
        if (VersionIndexStore.RESULT_STRICT_FAIL.equals(verification.result())) {
            // 一次有界重写：Qdrant 的批量写入可能部分成功，按稳定 ID 重写是幂等的
            indexStore.write(chunks);
            verification = indexStore.verify(version.getId(), chunks);
        }
        if (VersionIndexStore.RESULT_STRICT_FAIL.equals(verification.result())) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "索引核对未通过（期望 " + verification.expectedCount() + "，实际 " + verification.actualCount() + "）");
        }
        intentCreator.markIndexed(version.getId());
        if (VersionIndexStore.RESULT_ACK_ONLY.equals(verification.result())) {
            log.warn("索引后端不可枚举，版本 {} 只做了写入确认（ack-only）", version.getId());
        }
    }

    /**
     * 激活重试：CAS 失败时重新读取 generation 再试（有界），旧执行者拿不到期望 generation 就退出。
     * “目标已活动”的幂等判断在 {@link VersionActivationService#activate} 内完成（它同时修复镜像不一致）。
     */
    private void activateWithRetry(String documentId, String versionId, Integer rollbackFrom) {
        ResponseStatusException last = null;
        for (int attempt = 0; attempt < ACTIVATION_ATTEMPTS; attempt++) {
            Document document = docRepo.findById(documentId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在"));
            try {
                activation.activate(documentId, versionId, document.getActiveGeneration(), rollbackFrom);
                return;
            } catch (ResponseStatusException conflict) {
                if (conflict.getStatusCode() != HttpStatus.CONFLICT) throw conflict;
                last = conflict;
            }
        }
        throw last == null ? new ResponseStatusException(HttpStatus.CONFLICT, "激活失败") : last;
    }

    // ------------------------------------------------------------------ 版本

    public List<DocumentVersion> getDocumentVersions(String documentId) {
        return versionRepo.findByDocumentIdOrderByVersionNoDesc(documentId);
    }

    public String getDocumentSpaceId(String documentId) {
        return docRepo.findById(documentId)
                .map(Document::getSpaceId)
                .orElseThrow(() -> new IllegalArgumentException("文档不存在: " + documentId));
    }

    /**
     * 文档所属空间（D-06-2）：不存在时返回空，由控制器统一映射成 403，
     * 不向调用方泄露“文档是否存在”。
     */
    public java.util.Optional<String> findDocumentSpaceId(String documentId) {
        if (documentId == null || documentId.isBlank()) {
            return java.util.Optional.empty();
        }
        return docRepo.findById(documentId).map(Document::getSpaceId);
    }

    public DocumentVersion getActiveVersion(String documentId) {
        Document document = docRepo.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("文档不存在: " + documentId));
        if (document.getActiveVersionId() == null) {
            throw new IllegalArgumentException("文档没有活跃版本: " + documentId);
        }
        return versionRepo.findById(document.getActiveVersionId())
                .orElseThrow(() -> new IllegalArgumentException("文档没有活跃版本: " + documentId));
    }

    /**
     * 回滚：先核验目标 chunk 完整性，再核验/补齐目标索引，最后 CAS 激活（generation+1）。
     * 任一步失败都保持当前活动版本不变。
     */
    public DocumentVersion rollbackToVersion(String documentId, int targetVersionNo) {
        Document document = docRepo.findById(documentId)
                .orElseThrow(() -> new IllegalArgumentException("文档不存在: " + documentId));
        List<DocumentVersion> all = versionRepo.findByDocumentIdOrderByVersionNoDesc(documentId);
        DocumentVersion target = versionRepo.findByDocumentIdAndVersionNo(documentId, targetVersionNo)
                .orElseThrow(() -> new IllegalArgumentException("版本不存在: " + targetVersionNo));

        List<Chunk> targetChunks = chunkRepo.findByVersionId(target.getId());
        if (!document.getSpaceId().equals(target.getSpaceId())
                || !VersionStatus.isIndexed(target.getParseStatus()) || targetChunks.isEmpty()
                || targetChunks.size() != target.getChunkCount()
                || targetChunks.stream().anyMatch(c -> !documentId.equals(c.getDocumentId())
                || !target.getSpaceId().equals(c.getSpaceId()) || !target.getId().equals(c.getVersionId())
                || c.getContent() == null || c.getContent().isBlank())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "回滚目标内容不完整或未就绪");
        }
        if (target.getIndexHash() != null
                && !target.getIndexHash().equals(VersionIntentCreator.indexHash(targetChunks))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "回滚目标内容指纹不一致");
        }
        int previousActiveNo = all.stream()
                .filter(DocumentVersion::isActive)
                .mapToInt(DocumentVersion::getVersionNo)
                .findFirst()
                .orElse(0);
        // 目标已是活动版本且镜像/启用状态一致：幂等返回，不做无意义重写
        if (target.getId().equals(document.getActiveVersionId())
                && versionRepo.countByDocumentIdAndActiveTrue(documentId) == 1
                && targetChunks.stream().allMatch(Chunk::isEnabled)) {
            return target;
        }
        ensureIndexReady(target, targetChunks);
        activateWithRetry(documentId, target.getId(), previousActiveNo);
        evictSpaceCache(document.getSpaceId());
        DocumentVersion reloaded = versionRepo.findById(target.getId()).orElse(target);
        log.info("回滚完成：document={} targetVersion={} generation={}",
                documentId, targetVersionNo, reloaded.getGeneration());
        return reloaded;
    }

    private void ensureIndexReady(DocumentVersion version, List<Chunk> chunks) {
        VersionIndexStore.Verification verification = indexStore.verify(version.getId(), chunks);
        if (!verification.strictOk()) {
            // 严格核对不通过（或后端不可枚举）：先幂等重写目标版本，再核对一次。
            Set<String> missingIds = verification.missing();
            List<Chunk> missing = verification.missing().isEmpty() ? chunks
                    : chunks.stream().filter(c -> missingIds.contains(c.getId())).toList();
            indexStore.write(missing);
            verification = indexStore.verify(version.getId(), chunks);
        }
        if (VersionIndexStore.RESULT_STRICT_FAIL.equals(verification.result())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "回滚目标索引不完整（缺失 " + verification.missing().size() + "，多余 " + verification.extra().size() + "）");
        }
    }

    public IndexReconciler.Report reconcile(String spaceId, boolean dryRun) {
        return reconciler.reconcile(spaceId, dryRun);
    }

    // ------------------------------------------------------------------ 检索

    public List<Chunk> searchChunks(String spaceId, String query, int topK) {
        return retrieve(spaceId, query, topK).stream().map(RetrievedChunk::chunk).toList();
    }

    /**
     * 检索并保留分数来源：向量命中带原始向量分；BM25 带词项分；DB 回落只有词项分；
     * hybrid 带 RRF 名次；重排另记 {@code rerankScore}；缺失即 {@code null}。
     */
    public List<RetrievedChunk> retrieve(String spaceId, String query, int topK) {
        return retrieve(spaceId, query, topK, retrievalMode, rerankMode);
    }

    /** 显式指定检索模式（评测/接口可覆盖配置默认值），重排沿用配置默认值。 */
    public List<RetrievedChunk> retrieve(String spaceId, String query, int topK, String mode) {
        return retrieve(spaceId, query, topK, mode, rerankMode);
    }

    /**
     * 显式指定检索模式与重排（评测/接口可覆盖配置默认值）。
     *
     * <p>降级边界（D-04 冻结）：BM25 不可用只降级该路（走 dense）；dense 失败走 DB 词项回落；
     * 重排超时/异常/空结果回退原顺序。任何降级都不扩大 scope，候选始终过同一道资格门。
     */
    public List<RetrievedChunk> retrieve(String spaceId, String query, int topK, String mode, String rerank) {
        String normalizedMode = normalizeMode(mode);
        String normalizedRerank = normalizeRerank(rerank);
        int target = Math.max(1, topK);
        boolean rerankOn = "local".equals(normalizedRerank);
        // 有重排或融合时需要比 topK 更宽的候选池，否则重排无候选可换
        int channelK = rerankOn || "hybrid".equals(normalizedMode) ? CANDIDATE_POOL : target;

        List<RetrievedChunk> candidates;
        if ("bm25".equals(normalizedMode)) {
            Bm25Retriever.Result result = bm25Retriever.search(spaceId, query, channelK);
            if (Bm25Retriever.STATUS_OK.equals(result.status()) || !result.chunks().isEmpty()) {
                candidates = result.chunks();
            } else {
                log.warn("BM25 通道不可用（{}），本请求降级到 dense", result.status());
                candidates = retrieveDense(spaceId, query, channelK);
            }
        } else if ("hybrid".equals(normalizedMode)) {
            candidates = retrieveHybrid(spaceId, query, channelK);
        } else {
            candidates = retrieveDense(spaceId, query, channelK);
        }

        if (!rerankOn) {
            return limit(candidates, target);
        }
        return limit(applyRerank(query, candidates), target);
    }

    /**
     * 双路融合：dense 与 bm25 各自取候选池，经 RRF（k=60）合并。
     * BM25 不可用时只用 dense 候选（不假装融合）；两路都空则返回空。
     */
    private List<RetrievedChunk> retrieveHybrid(String spaceId, String query, int candidateK) {
        List<RetrievedChunk> dense = retrieveDense(spaceId, query, candidateK);
        Bm25Retriever.Result bm25 = bm25Retriever.search(spaceId, query, candidateK);
        if (!Bm25Retriever.STATUS_OK.equals(bm25.status()) && bm25.chunks().isEmpty()) {
            log.warn("融合检索：BM25 通道不可用（{}），本请求只用 dense 候选", bm25.status());
            return dense;
        }
        List<RrfFusion.Fused> fused = RrfFusion.fuse(dense, bm25.chunks(), candidateK);
        List<RetrievedChunk> merged = new ArrayList<>();
        int rank = 1;
        for (RrfFusion.Fused item : fused) {
            merged.add(new RetrievedChunk(item.chunk(), RetrievedChunk.SOURCE_HYBRID,
                    item.vectorScore(), item.lexicalScore(), item.bm25Score(), rank++, null));
        }
        return merged;
    }

    /**
     * 有界重排：只对已通过资格门的候选重排/截断，输出必须是候选子集（不扩 scope）。
     * 重排器异常或输出为空时回退融合顺序；降级不影响 DB 事实与授权。
     */
    private List<RetrievedChunk> applyRerank(String query, List<RetrievedChunk> candidates) {
        if (candidates.isEmpty()) {
            return candidates;
        }
        Reranker.Result result;
        try {
            result = reranker.rerank(query, candidates);
        } catch (RuntimeException e) {
            log.warn("重排器异常（{}），回退原顺序", e.getClass().getSimpleName());
            return candidates;
        }
        Set<String> allowed = new HashSet<>();
        for (RetrievedChunk candidate : candidates) allowed.add(candidate.chunk().getId());
        List<RetrievedChunk> safe = result.chunks() == null ? List.of() : result.chunks().stream()
                .filter(item -> item != null && item.chunk() != null && allowed.contains(item.chunk().getId()))
                .toList();
        if (safe.isEmpty()) {
            log.warn("重排结果为空或越界（model={}，fallback={}），回退原顺序",
                    result.model(), result.fallbackReason());
            return candidates;
        }
        if (result.fallbackReason() != null) {
            log.warn("重排降级：model={} reason={} elapsedMs={}，顺序回退且 scope 不变",
                    result.model(), result.fallbackReason(), result.elapsedMs());
        } else {
            log.debug("重排完成：model={} candidates={} output={} elapsedMs={} scores={}",
                    result.model(), candidates.size(), safe.size(), result.elapsedMs(), result.scores());
        }
        return safe;
    }

    private List<RetrievedChunk> limit(List<RetrievedChunk> chunks, int limit) {
        if (chunks.size() <= limit) return chunks;
        return List.copyOf(chunks.subList(0, limit));
    }

    private List<RetrievedChunk> retrieveDense(String spaceId, String query, int topK) {
        List<RetrievedChunk> fromVector = new ArrayList<>();
        try {
            Filter.Expression filterExpr = new Filter.Expression(
                    Filter.ExpressionType.EQ, new Filter.Key("space_id"), new Filter.Value(spaceId));
            SearchRequest request = SearchRequest.builder()
                    .query(query)
                    .topK(topK)
                    .filterExpression(filterExpr)
                    .build();
            List<org.springframework.ai.document.Document> results = vectorStore.similaritySearch(request);
            if (results != null) {
                for (org.springframework.ai.document.Document document : results) {
                    Chunk chunk = chunkFromDocument(document, spaceId);
                    if (chunk != null) {
                        fromVector.add(RetrievedChunk.fromVector(chunk, document.getScore()));
                    }
                }
            }
        } catch (Exception e) {
            log.warn("向量检索失败，改用数据库核验路径（{}）", e.getClass().getSimpleName());
        }
        if (!fromVector.isEmpty()) {
            return fromVector;
        }
        // MySQL 保留 chunk、进程内向量库重启后为空：回落 DB，但同样按活动版本/空间复核
        return retrieveFromDatabase(spaceId, query, topK);
    }

    private List<RetrievedChunk> retrieveFromDatabase(String spaceId, String query, int topK) {
        String queryLower = query.toLowerCase();
        return chunkRepo.findBySpaceIdAndEnabledTrue(spaceId).stream()
                .filter(chunk -> isCurrentChunk(chunk, spaceId, new HashMap<>()))
                .map(chunk -> Map.entry(chunk, scoreSimilarity(chunk.getContent().toLowerCase(), queryLower)))
                .filter(entry -> entry.getValue() >= MIN_SEARCH_SCORE)
                .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                .limit(topK)
                .map(entry -> RetrievedChunk.fromDatabase(entry.getKey(), entry.getValue()))
                .toList();
    }

    private Chunk chunkFromDocument(org.springframework.ai.document.Document document, String requestedSpaceId) {
        Map<String, Object> meta = document.getMetadata();
        String chunkId = meta.get("chunk_id") != null ? String.valueOf(meta.get("chunk_id")) : null;
        String versionId = meta.get("version_id") != null ? String.valueOf(meta.get("version_id")) : null;
        String spaceId = meta.get("space_id") != null ? String.valueOf(meta.get("space_id")) : null;
        String documentId = meta.get("document_id") != null ? String.valueOf(meta.get("document_id")) : null;
        if (chunkId == null || versionId == null || !requestedSpaceId.equals(spaceId) || documentId == null) {
            return null;
        }
        return chunkRepo.findById(chunkId)
                .filter(chunk -> versionId.equals(chunk.getVersionId()) && documentId.equals(chunk.getDocumentId()))
                .filter(chunk -> isCurrentChunk(chunk, requestedSpaceId, new HashMap<>()))
                .orElse(null);
    }

    /**
     * 最终上下文资格（S2 冻结不变量）：见 {@link ChunkEligibility}，dense/bm25/hybrid 共用同一道门。
     */
    private boolean isCurrentChunk(Chunk chunk, String spaceId, Map<String, Boolean> documentCache) {
        return eligibility.isCurrent(chunk, spaceId, documentCache);
    }

    // ------------------------------------------------------------------ 内部

    private void evictSpaceCache(String spaceId) {
        SemanticCache cache = cacheProvider.getIfAvailable();
        if (cache == null) return;
        try {
            cache.evictSpace(spaceId);
        } catch (Exception e) {
            log.warn("清理空间 {} 语义缓存失败（派生数据，忽略）：{}", spaceId, e.getClass().getSimpleName());
        }
    }

    /** 供缓存 scope 计算使用（S2-AC-06）。 */
    public String cacheScope(String spaceId, String userId) {
        return scopeService.scopeFor(spaceId, userId);
    }

    private ExtractedText extract(MultipartFile file, String filename) throws IOException {
        byte[] bytes = file.getBytes();
        if (filename != null && filename.toLowerCase().endsWith(".pdf")) {
            try {
                List<org.springframework.ai.document.Document> pages =
                        new PagePdfDocumentReader(new ByteArrayResource(bytes)).get();
                StringBuilder text = new StringBuilder();
                List<com.kbqa.kb.retrieval.PageSpan> spans = new ArrayList<>();
                int pageNumber = 1;
                for (org.springframework.ai.document.Document page : pages) {
                    String pageText = page.getText();
                    if (pageText == null || pageText.isBlank()) {
                        pageNumber++;
                        continue;
                    }
                    if (!text.isEmpty()) text.append("\n\n");
                    int start = text.length();
                    text.append(pageText);
                    // PDF 的页边界是抽取器给的事实：按区间落页，不猜页码
                    spans.add(new com.kbqa.kb.retrieval.PageSpan(pageNumber, start, text.length()));
                    pageNumber++;
                }
                return new ExtractedText(text.toString(), spans);
            } catch (Exception e) {
                log.warn("PDF parse failed for '{}': {}", filename, e.getMessage());
                throw new IllegalArgumentException("PDF 解析失败，请确认文件未损坏");
            }
        }
        return ExtractedText.of(new String(bytes, StandardCharsets.UTF_8));
    }

    private double scoreSimilarity(String text, String query) {
        Set<String> textTokens = tokenize(text);
        Set<String> queryTokens = tokenize(query);
        if (queryTokens.isEmpty() || textTokens.isEmpty()) return 0;
        long matches = queryTokens.stream().filter(textTokens::contains).count();
        return (double) matches / Math.sqrt(textTokens.size() * queryTokens.size());
    }

    private Set<String> tokenize(String text) {
        Set<String> tokens = new HashSet<>();
        for (String word : text.split("\\s+")) {
            if (word.isBlank()) continue;
            for (char c : word.toCharArray()) {
                if (isCjk(c)) {
                    tokens.add(String.valueOf(c));
                } else if (Character.isLetterOrDigit(c)) {
                    tokens.add(String.valueOf(Character.toLowerCase(c)));
                }
            }
        }
        return tokens;
    }

    private boolean isCjk(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF') || (c >= '\u3400' && c <= '\u4DBF');
    }

    private String sha256Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] hash = md.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            return "unknown";
        }
    }
}
