package com.kbqa.kb.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "kb_message", indexes = {
        @Index(name = "idx_kb_message_conversation", columnList = "conversation_id"),
        @Index(name = "idx_kb_message_space", columnList = "space_id"),
        @Index(name = "idx_kb_message_user", columnList = "user_id")
})
public class KbMessage {

    @Id
    @Column(length = 36)
    private String id;

    @Column(name = "space_id", nullable = false)
    private String spaceId;

    @Column(name = "conversation_id", nullable = false)
    private String conversationId;

    @Column(name = "message_id", nullable = false)
    private String messageId;

    @Column(name = "user_id", nullable = false)
    private String userId;

    @Column(nullable = false)
    private String role;

    @Column(nullable = false, length = 4000)
    private String content;

    @Column(length = 20)
    private String confidence;

    @Column(name = "top_score")
    private Double topScore;

    /** 答案可信状态（ANSWERED/CLARIFY/ABSTAIN/CONFLICT/ERROR）；历史消息为 null 表示未校验。 */
    @Column(name = "answer_status", length = 20)
    private String answerStatus;

    /** 状态原因码（NO_EVIDENCE / UNSUPPORTED_CLAIM / …）。 */
    @Column(name = "status_reason", length = 40)
    private String statusReason;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @PrePersist
    void prePersist() {
        if (id == null) id = UUID.randomUUID().toString();
        if (createdAt == null) createdAt = Instant.now();
    }

    public KbMessage() {}

    public KbMessage(String spaceId, String conversationId, String messageId, String userId,
                     String role, String content, String confidence, Double topScore) {
        this.spaceId = spaceId;
        this.conversationId = conversationId;
        this.messageId = messageId;
        this.userId = userId;
        this.role = role;
        this.content = content;
        this.confidence = confidence;
        this.topScore = topScore;
    }

    public String getId() { return id; }
    public String getSpaceId() { return spaceId; }
    public String getConversationId() { return conversationId; }
    public String getMessageId() { return messageId; }
    public String getUserId() { return userId; }
    public String getRole() { return role; }
    public String getContent() { return content; }
    public String getConfidence() { return confidence; }
    public Double getTopScore() { return topScore; }
    public String getAnswerStatus() { return answerStatus; }
    public String getStatusReason() { return statusReason; }
    public void setAnswerStatus(String answerStatus) { this.answerStatus = answerStatus; }
    public void setStatusReason(String statusReason) { this.statusReason = statusReason; }
    public Instant getCreatedAt() { return createdAt; }
}
