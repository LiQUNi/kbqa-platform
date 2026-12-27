package com.kbqa.kb.repository;

import com.kbqa.kb.entity.PermissionRule;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public interface PermissionRuleRepository extends JpaRepository<PermissionRule, String> {
    List<PermissionRule> findBySpaceId(String spaceId);
}
