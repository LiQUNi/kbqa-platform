package com.kbqa.gateway.repository;

import com.kbqa.gateway.entity.LlmUsageRecord;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;

public interface LlmUsageRecordRepository extends JpaRepository<LlmUsageRecord, String> {

    List<LlmUsageRecord> findByCreatedAtBetweenOrderByCreatedAtDesc(Instant from, Instant to);

    List<LlmUsageRecord> findBySpaceIdAndCreatedAtBetweenOrderByCreatedAtDesc(String spaceId, Instant from, Instant to);

    long countByOutcome(String outcome);

    long countByScene(String scene);

    /** 幂等判定：同一 trace + attempt 是否已经落库。 */
    boolean existsByTraceIdAndAttemptNo(String traceId, Integer attemptNo);
}
