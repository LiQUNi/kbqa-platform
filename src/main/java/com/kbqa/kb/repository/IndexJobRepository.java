package com.kbqa.kb.repository;

import com.kbqa.kb.entity.IndexJob;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface IndexJobRepository extends JpaRepository<IndexJob, String> {
    Optional<IndexJob> findByIdempotencyKey(String idempotencyKey);
    List<IndexJob> findByStatusIn(List<String> statuses);
    List<IndexJob> findBySpaceIdAndStatusIn(String spaceId, List<String> statuses);
}
