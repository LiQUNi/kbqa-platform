package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * 持久化的索引任务（D-03 冻结，不引入消息中间件）。
 *
 * <p>存在意义有两个：① 幂等键落库，重复提交不放大副作用；② 进程在“索引写入/激活”之间退出后，
 * 启动时能按已提交的 chunk 续跑，而不是停在没人知道的中间态。
 */
@Entity
@Table(name = "kb_index_job",
        uniqueConstraints = @UniqueConstraint(name = "uk_kb_index_job_key", columnNames = "idempotency_key"),
        indexes = @Index(name = "idx_kb_index_job_status", columnList = "status"))
public class IndexJob {

    public static final String PENDING = "PENDING";
    public static final String RUNNING = "RUNNING";
    public static final String SUCCEEDED = "SUCCEEDED";
    public static final String FAILED = "FAILED";

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "document_id", length = 36)
    private String documentId;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(name = "version_id", length = 36)
    private String versionId;

    @Column(name = "idempotency_key", length = 128)
    private String idempotencyKey;

    @Column(name = "input_hash", length = 64, nullable = false)
    private String inputHash;

    @Column(nullable = false, length = 16)
    private String status = PENDING;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "last_error", length = 500)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    public IndexJob() {
    }

    public IndexJob(String spaceId, String documentId, String inputHash, String idempotencyKey) {
        this.spaceId = spaceId;
        this.documentId = documentId;
        this.inputHash = inputHash;
        this.idempotencyKey = idempotencyKey;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getDocumentId() { return documentId; }
    public void setDocumentId(String documentId) { this.documentId = documentId; }
    public String getSpaceId() { return spaceId; }
    public void setSpaceId(String spaceId) { this.spaceId = spaceId; }
    public String getVersionId() { return versionId; }
    public void setVersionId(String versionId) { this.versionId = versionId; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public String getInputHash() { return inputHash; }
    public void setInputHash(String inputHash) { this.inputHash = inputHash; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public int getAttempts() { return attempts; }
    public void setAttempts(int attempts) { this.attempts = attempts; }
    public String getLastError() { return lastError; }
    public void setLastError(String lastError) { this.lastError = lastError; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
    public Instant getFinishedAt() { return finishedAt; }
    public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }
}
