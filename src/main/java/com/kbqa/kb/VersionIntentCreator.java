package com.kbqa.kb;

import com.kbqa.kb.entity.Chunk;
import com.kbqa.kb.entity.Document;
import com.kbqa.kb.entity.DocumentVersion;
import com.kbqa.kb.repository.ChunkRepository;
import com.kbqa.kb.repository.DocumentRepository;
import com.kbqa.kb.repository.DocumentVersionRepository;
import com.kbqa.kb.retrieval.ChunkDraft;
import com.kbqa.kb.retrieval.ChunkingStrategy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 索引“意图”事务：只做 DB 写入并提交，把版本与 chunk 变成可续跑的事实。
 *
 * <p>锁文档行后分配版本号，所以同一文档的并发上传在这里串行化；向量写入放在本事务之外，
 * 提交后再写索引并核对（见 {@link VersionIndexStore}），最后用 CAS 激活。
 */
@Service
public class VersionIntentCreator {

    private static final Logger log = LoggerFactory.getLogger(VersionIntentCreator.class);

    private final DocumentRepository docRepo;
    private final DocumentVersionRepository versionRepo;
    private final ChunkRepository chunkRepo;
    private final ChunkingStrategy chunking;

    public VersionIntentCreator(DocumentRepository docRepo,
                                DocumentVersionRepository versionRepo,
                                ChunkRepository chunkRepo,
                                ChunkingStrategy chunking) {
        this.docRepo = docRepo;
        this.versionRepo = versionRepo;
        this.chunkRepo = chunkRepo;
        this.chunking = chunking;
    }

    public record Prepared(Document document, DocumentVersion version, List<Chunk> chunks,
                           long expectedGeneration, int previousActiveVersionNo) {
    }

    @Transactional
    public Prepared prepare(String spaceId, String filename, String mimeType, String content,
                            String contentHash, String jobId) {
        return prepare(spaceId, filename, mimeType, ExtractedText.of(content), contentHash, jobId);
    }

    @Transactional
    public Prepared prepare(String spaceId, String filename, String mimeType, ExtractedText extracted,
                            String contentHash, String jobId) {
        String content = extracted.text();
        Document document = docRepo.findBySpaceIdAndFilename(spaceId, filename)
                .orElseGet(() -> new Document(spaceId, filename, mimeType));
        if (document.getMimeType() == null) document.setMimeType(mimeType);
        document.setStatus("indexing");
        document = docRepo.save(document);
        long expectedGeneration = document.getActiveGeneration();

        List<DocumentVersion> existing = versionRepo.findByDocumentIdOrderByVersionNoDesc(document.getId());
        int versionNo = existing.isEmpty() ? 1 : existing.get(0).getVersionNo() + 1;
        int previousActiveNo = existing.stream().filter(DocumentVersion::isActive)
                .mapToInt(DocumentVersion::getVersionNo).findFirst().orElse(0);

        DocumentVersion version = new DocumentVersion(document.getId(), spaceId, versionNo);
        version.setActive(false);
        version.setContentHash(contentHash);
        version.setParseStatus(VersionStatus.PARSING);
        version.setIndexJobId(jobId);
        version = versionRepo.save(version);

        List<Chunk> chunks = chunksOf(extracted, version.getId(), spaceId, document.getId());
        chunks.forEach(chunk -> chunk.setEnabled(false));
        chunkRepo.saveAll(chunks);

        version.setChunkCount(chunks.size());
        version.setIndexHash(indexHash(chunks));
        version.setParseStatus(VersionStatus.EMBEDDING);
        version = versionRepo.save(version);
        log.info("索引意图已提交：document={} version={} chunks={} chunking={}",
                document.getId(), versionNo, chunks.size(), chunking.name());
        return new Prepared(document, version, chunks, expectedGeneration, previousActiveNo);
    }

    @Transactional
    public void markFailed(String documentId, String versionId, String reason) {
        versionRepo.findById(versionId).ifPresent(version -> {
            version.setParseStatus(VersionStatus.FAILED);
            versionRepo.save(version);
        });
        if (documentId != null) {
            docRepo.findById(documentId).ifPresent(document -> {
                if (document.getActiveVersionId() == null) {
                    document.setStatus("failed");
                    docRepo.save(document);
                }
            });
        }
        log.warn("版本 {} 标记 FAILED：{}", versionId, reason);
    }

    /** chunk 集合内容指纹：按 chunkIndex 排序后对 “chunkId:sha256(content)” 求 sha256。 */
    public static String indexHash(List<Chunk> chunks) {
        List<Chunk> ordered = new ArrayList<>(chunks);
        ordered.sort(Comparator.comparingInt(Chunk::getChunkIndex));
        StringBuilder sb = new StringBuilder();
        for (Chunk chunk : ordered) {
            sb.append(chunk.getId()).append(':').append(sha256Hex(chunk.getContent())).append('\n');
        }
        return sha256Hex(sb.toString());
    }

    /** 索引核对通过后才允许进入 INDEXED。 */
    @Transactional
    public DocumentVersion markIndexed(String versionId) {
        DocumentVersion version = versionRepo.findById(versionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "版本不存在"));
        version.setParseStatus(VersionStatus.INDEXED);
        return versionRepo.save(version);
    }

    @Transactional
    public DocumentVersion markUnverified(String versionId) {
        DocumentVersion version = versionRepo.findById(versionId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "版本不存在"));
        version.setParseStatus(VersionStatus.UNVERIFIED);
        return versionRepo.save(version);
    }

    /** 按已冻结的切分策略生成 chunk，并把定位信息（区间/页/标题路径/hash）一并写入。 */
    List<Chunk> chunksOf(ExtractedText extracted, String versionId, String spaceId, String docId) {
        List<Chunk> chunks = new ArrayList<>();
        List<ChunkDraft> drafts = chunking.split(extracted.text(), extracted.pages());
        for (int index = 0; index < drafts.size(); index++) {
            ChunkDraft draft = drafts.get(index);
            Chunk chunk = new Chunk(versionId, spaceId, docId, draft.content(), index);
            chunk.setHeading(draft.headingPath());
            chunk.setPageNumber(draft.pageNumber());
            chunk.setCharStart(draft.charStart());
            chunk.setCharEnd(draft.charEnd());
            chunk.setContentHash(draft.contentHash());
            chunks.add(chunk);
        }
        return chunks;
    }

    static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hash) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
