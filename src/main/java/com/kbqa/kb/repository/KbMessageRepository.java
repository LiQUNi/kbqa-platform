package com.kbqa.kb.repository;

import com.kbqa.kb.entity.KbMessage;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface KbMessageRepository extends JpaRepository<KbMessage, String> {
    List<KbMessage> findByConversationIdOrderByCreatedAtAsc(String conversationId);
    List<KbMessage> findBySpaceIdAndConversationIdOrderByCreatedAtAsc(String spaceId, String conversationId);
    List<KbMessage> findBySpaceIdAndConversationIdAndUserIdOrderByCreatedAtAsc(String spaceId, String conversationId, String userId);
    boolean existsByConversationIdAndSpaceIdNot(String conversationId, String spaceId);
    boolean existsByConversationIdAndUserIdNot(String conversationId, String userId);
    Optional<KbMessage> findByMessageId(String messageId);
    void deleteByConversationId(String conversationId);
}
