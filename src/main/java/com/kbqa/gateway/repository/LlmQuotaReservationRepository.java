package com.kbqa.gateway.repository;

import com.kbqa.gateway.entity.LlmQuotaReservation;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface LlmQuotaReservationRepository extends JpaRepository<LlmQuotaReservation, String> {

    Optional<LlmQuotaReservation> findByTraceId(String traceId);

    List<LlmQuotaReservation> findByCreatedAtGreaterThanEqual(Instant from);

    List<LlmQuotaReservation> findByStatusAndExpiresAtBefore(String status, Instant now);
}
