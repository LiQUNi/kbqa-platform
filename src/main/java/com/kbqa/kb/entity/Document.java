package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kb_document",
        uniqueConstraints = @UniqueConstraint(
                name = "uk_kb_document_space_filename",
                columnNames = {"space_id", "filename"}))
public class Document {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(nullable = false)
    private String filename;

    @Column(name = "mime_type")
    private String mimeType;

    // pending | indexing | ready | failed
    @Column(nullable = false)
    private String status = "pending";

    /** 活动版本指针：唯一的“哪个版本现在可用”事实；null 表示没有可用版本。 */
    @Column(name = "active_version_id", length = 36)
    private String activeVersionId;

    /** 单调递增的切换代数；每次成功激活 +1，用于 CAS 与旧 worker fencing。 */
    @Column(name = "active_generation", nullable = false)
    private long activeGeneration;

    @Column(name = "creator_id")
    private String creatorId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        createdAt = Instant.now();
        updatedAt = createdAt;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = Instant.now();
    }

    public Document() {}

    public Document(String spaceId, String filename, String mimeType) {
        this.spaceId = spaceId;
        this.filename = filename;
        this.mimeType = mimeType;
    }

    public String getId() { return id; }
    public void setId(String id) { this.id = id; }
    public String getSpaceId() { return spaceId; }
    public void setSpaceId(String spaceId) { this.spaceId = spaceId; }
    public String getFilename() { return filename; }
    public void setFilename(String filename) { this.filename = filename; }
    public String getMimeType() { return mimeType; }
    public void setMimeType(String mimeType) { this.mimeType = mimeType; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public String getActiveVersionId() { return activeVersionId; }
    public void setActiveVersionId(String activeVersionId) { this.activeVersionId = activeVersionId; }
    public long getActiveGeneration() { return activeGeneration; }
    public void setActiveGeneration(long activeGeneration) { this.activeGeneration = activeGeneration; }
    public String getCreatorId() { return creatorId; }
    public void setCreatorId(String creatorId) { this.creatorId = creatorId; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
}
