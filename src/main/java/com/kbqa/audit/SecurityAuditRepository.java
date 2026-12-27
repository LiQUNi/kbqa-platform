package com.kbqa.audit;

import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

@Repository
public interface SecurityAuditRepository extends JpaRepository<SecurityAuditLog, String> {

    List<SecurityAuditLog> findByResourceTypeAndResourceIdOrderByOccurredAtDesc(String resourceType, String resourceId);

    List<SecurityAuditLog> findByActorOrderByOccurredAtDesc(String actor);
}
