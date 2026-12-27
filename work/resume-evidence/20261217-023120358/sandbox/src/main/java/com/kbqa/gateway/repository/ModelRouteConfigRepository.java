package com.kbqa.gateway.repository;

import com.kbqa.gateway.entity.ModelRouteConfig;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface ModelRouteConfigRepository extends JpaRepository<ModelRouteConfig, String> {

    Optional<ModelRouteConfig> findByRouteKey(String routeKey);
}
