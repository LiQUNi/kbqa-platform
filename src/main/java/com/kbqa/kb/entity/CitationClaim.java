package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * claim 与证据的结构化关联边（D-05）。只追加，不覆盖历史。
 *
 * <p>历史消息没有 claim 边时保持为空，不静默重绑到新政策；重新生成会产生新的 messageId 与新边。
 */
@Entity
@Table(name = "kb_citation_claim", indexes = {
        @Index(name = "idx_kb_claim_message", columnList = "message_id"),
        @Index(name = "idx_kb_claim_space", columnList = "space_id"),
        @Index(name = "idx_kb_claim_chunk", columnList = "chunk_id")
})
public class CitationClaim {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "message_id", nullable = false)
    private String messageId;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(name = "claim_id", nullable = false, length = 60)
    private String claimId;

    @Column(name = "claim_text", nullable = false, length = 1000)
    private String claimText;

    @Column(name = "chunk_id")
    private String chunkId;

    @Column(name = "version_id")
    private String versionId;

    @Column(name = "document_id")
    private String documentId;

    @Column(name = "char_start")
    private Integer charStart;

    @Column(name = "char_end")
    private Integer charEnd;

    @Column(name = "support", nullable = false, length = 16)
    private String support;

    @Column(name = "failure_code", length = 32)
    private String failureCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        if (createdAt == null) createdAt = Instant.now();
    }

    public CitationClaim() {
    }

    public CitationClaim(String messageId, String spaceId, String claimId, String claimText,
                         String chunkId, String versionId, String documentId, Integer charStart,
                         Integer charEnd, String support, String failureCode) {
        this.messageId = messageId;
        this.spaceId = spaceId;
        this.claimId = claimId;
        this.claimText = claimText;
        this.chunkId = chunkId;
        this.versionId = versionId;
        this.documentId = documentId;
        this.charStart = charStart;
        this.charEnd = charEnd;
        this.support = support;
        this.failureCode = failureCode;
    }

    public String getId() { return id; }
    public String getMessageId() { return messageId; }
    public String getSpaceId() { return spaceId; }
    public String getClaimId() { return claimId; }
    public String getClaimText() { return claimText; }
    public String getChunkId() { return chunkId; }
    public String getVersionId() { return versionId; }
    public String getDocumentId() { return documentId; }
    public Integer getCharStart() { return charStart; }
    public Integer getCharEnd() { return charEnd; }
    public String getSupport() { return support; }
    public String getFailureCode() { return failureCode; }
    public Instant getCreatedAt() { return createdAt; }
}
