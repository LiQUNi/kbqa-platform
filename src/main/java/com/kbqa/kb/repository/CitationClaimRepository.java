package com.kbqa.kb.repository;

import com.kbqa.kb.entity.CitationClaim;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface CitationClaimRepository extends JpaRepository<CitationClaim, String> {

    List<CitationClaim> findByMessageIdOrderByClaimIdAsc(String messageId);

    long countByMessageId(String messageId);
}
