package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kb_citation", indexes = {
        @Index(name = "idx_kb_citation_message", columnList = "message_id"),
        @Index(name = "idx_kb_citation_space", columnList = "space_id")
})
public class Citation {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "message_id", nullable = false)
    private String messageId;

    @Column(name = "document_id", nullable = false)
    private String documentId;

    @Column(name = "version_id")
    private String versionId;

    @Column(name = "chunk_id")
    private String chunkId;

    @Column(nullable = false)
    private double score;

    /** 分数来源：vector（向量原始分）或 database（DB 词项分）；缺失为 null，不填 0。 */
    @Column(name = "score_source", length = 16)
    private String scoreSource;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        createdAt = Instant.now();
    }

    public Citation() {}

    public Citation(String messageId, String spaceId, String documentId, String versionId, String chunkId, double score) {
        this(messageId, spaceId, documentId, versionId, chunkId, score, null);
    }

    public Citation(String messageId, String spaceId, String documentId, String versionId, String chunkId,
                    double score, String scoreSource) {
        this.messageId = messageId;
        this.spaceId = spaceId;
        this.documentId = documentId;
        this.versionId = versionId;
        this.chunkId = chunkId;
        this.score = score;
        this.scoreSource = scoreSource;
    }

    public String getId() { return id; }
    public String getMessageId() { return messageId; }
    public String getDocumentId() { return documentId; }
    public String getVersionId() { return versionId; }
    public String getChunkId() { return chunkId; }
    public double getScore() { return score; }
    public String getScoreSource() { return scoreSource; }
    public String getSpaceId() { return spaceId; }
    public Instant getCreatedAt() { return createdAt; }
}
