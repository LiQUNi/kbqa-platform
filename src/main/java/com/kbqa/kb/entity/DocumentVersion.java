package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kb_document_version",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_kb_document_version",
                columnNames = {"document_id", "version_no"}))
public class DocumentVersion {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "document_id", nullable = false)
    private String documentId;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(name = "version_no", nullable = false)
    private int versionNo;

    @Column(name = "content_hash", length = 64)
    private String contentHash;

    // UPLOADING | PARSING | EMBEDDING | INDEXED | FAILED | UNVERIFIED（见 VersionStatus）
    @Column(name = "parse_status", nullable = false)
    private String parseStatus = "UPLOADING";

    @Column(nullable = false)
    private boolean active = true;

    /** 该版本被激活时的文档 generation 快照；未激活为 0。 */
    @Column(name = "version_generation", nullable = false)
    private long generation;

    /** chunk 集合内容指纹：sha256(按 chunkIndex 排序的 "chunkId:sha256(content)")。 */
    @Column(name = "index_hash", length = 64)
    private String indexHash;

    @Column(name = "index_job_id", length = 36)
    private String indexJobId;

    @Column(name = "activated_at")
    private Instant activatedAt;

    @Column(name = "chunk_count")
    private int chunkCount;

    @Column(name = "rollback_from_version")
    private Integer rollbackFromVersion;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        createdAt = Instant.now();
    }

    public DocumentVersion() {}

    public DocumentVersion(String documentId, String spaceId, int versionNo) {
        this.documentId = documentId;
        this.spaceId = spaceId;
        this.versionNo = versionNo;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getDocumentId() { return documentId; }
    public void setDocumentId(String documentId) { this.documentId = documentId; }
    public String getSpaceId() { return spaceId; }
    public void setSpaceId(String spaceId) { this.spaceId = spaceId; }
    public int getVersionNo() { return versionNo; }
    public void setVersionNo(int versionNo) { this.versionNo = versionNo; }
    public String getContentHash() { return contentHash; }
    public void setContentHash(String contentHash) { this.contentHash = contentHash; }
    public String getParseStatus() { return parseStatus; }
    public void setParseStatus(String parseStatus) { this.parseStatus = parseStatus; }
    public boolean isActive() { return active; }
    public void setActive(boolean active) { this.active = active; }
    public long getGeneration() { return generation; }
    public void setGeneration(long generation) { this.generation = generation; }
    public String getIndexHash() { return indexHash; }
    public void setIndexHash(String indexHash) { this.indexHash = indexHash; }
    public String getIndexJobId() { return indexJobId; }
    public void setIndexJobId(String indexJobId) { this.indexJobId = indexJobId; }
    public Instant getActivatedAt() { return activatedAt; }
    public void setActivatedAt(Instant activatedAt) { this.activatedAt = activatedAt; }
    public int getChunkCount() { return chunkCount; }
    public void setChunkCount(int chunkCount) { this.chunkCount = chunkCount; }
    public Integer getRollbackFromVersion() { return rollbackFromVersion; }
    public void setRollbackFromVersion(Integer rollbackFromVersion) { this.rollbackFromVersion = rollbackFromVersion; }
    public Instant getCreatedAt() { return createdAt; }
}
