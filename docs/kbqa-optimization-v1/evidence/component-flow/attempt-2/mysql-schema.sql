
/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET @OLD_CHARACTER_SET_RESULTS=@@CHARACTER_SET_RESULTS */;
/*!40101 SET @OLD_COLLATION_CONNECTION=@@COLLATION_CONNECTION */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_UNIQUE_CHECKS=@@UNIQUE_CHECKS, UNIQUE_CHECKS=0 */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `app_user` (
  `id` varchar(255) NOT NULL,
  `created_at` datetime(6) DEFAULT NULL,
  `password_hash` varchar(255) NOT NULL,
  `role` varchar(255) NOT NULL,
  `username` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `UK3k4cplvh82srueuttfkwnylq0` (`username`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_chunk` (
  `id` varchar(36) NOT NULL,
  `chunk_index` int DEFAULT NULL,
  `content` varchar(4000) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `document_id` varchar(255) NOT NULL,
  `enabled` bit(1) NOT NULL,
  `heading` varchar(500) DEFAULT NULL,
  `page_number` int DEFAULT NULL,
  `space_id` varchar(255) NOT NULL,
  `version_id` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_chunk_space_version` (`space_id`,`version_id`),
  KEY `idx_kb_chunk_document` (`document_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_citation` (
  `id` varchar(36) NOT NULL,
  `chunk_id` varchar(255) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `document_id` varchar(255) NOT NULL,
  `message_id` varchar(255) NOT NULL,
  `score` double NOT NULL,
  `space_id` varchar(255) NOT NULL,
  `version_id` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_citation_message` (`message_id`),
  KEY `idx_kb_citation_space` (`space_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_document` (
  `id` varchar(36) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `creator_id` varchar(255) DEFAULT NULL,
  `filename` varchar(255) NOT NULL,
  `mime_type` varchar(255) DEFAULT NULL,
  `space_id` varchar(255) NOT NULL,
  `status` varchar(255) NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kb_document_space_filename` (`space_id`,`filename`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_document_version` (
  `id` varchar(36) NOT NULL,
  `active` bit(1) NOT NULL,
  `chunk_count` int DEFAULT NULL,
  `content_hash` varchar(64) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `document_id` varchar(255) NOT NULL,
  `parse_status` varchar(255) NOT NULL,
  `rollback_from_version` int DEFAULT NULL,
  `space_id` varchar(255) NOT NULL,
  `version_no` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_kb_document_version` (`document_id`,`version_no`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_feedback` (
  `id` varchar(36) NOT NULL,
  `correction` varchar(4000) DEFAULT NULL,
  `created_at` datetime(6) NOT NULL,
  `message_id` varchar(255) NOT NULL,
  `reason` varchar(2000) DEFAULT NULL,
  `space_id` varchar(255) NOT NULL,
  `thumbs` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_feedback_message` (`message_id`),
  KEY `idx_kb_feedback_space` (`space_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_message` (
  `id` varchar(36) NOT NULL,
  `confidence` varchar(20) DEFAULT NULL,
  `content` varchar(4000) NOT NULL,
  `conversation_id` varchar(255) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `message_id` varchar(255) NOT NULL,
  `role` varchar(255) NOT NULL,
  `space_id` varchar(255) NOT NULL,
  `top_score` double DEFAULT NULL,
  `user_id` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_message_conversation` (`conversation_id`),
  KEY `idx_kb_message_space` (`space_id`),
  KEY `idx_kb_message_user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_permission_rule` (
  `id` varchar(36) NOT NULL,
  `action` varchar(255) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `effect` varchar(255) NOT NULL,
  `principal` varchar(255) NOT NULL,
  `resource_id` varchar(255) DEFAULT NULL,
  `resource_type` varchar(255) NOT NULL,
  `space_id` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_permission_space` (`space_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_space` (
  `id` varchar(36) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `default_permission` varchar(255) NOT NULL,
  `description` varchar(2000) DEFAULT NULL,
  `embedding_model` varchar(255) DEFAULT NULL,
  `name` varchar(255) NOT NULL,
  `updated_at` datetime(6) DEFAULT NULL,
  `visibility` varchar(255) NOT NULL,
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `kb_space_member` (
  `id` varchar(36) NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `role` varchar(255) NOT NULL,
  `space_id` varchar(255) NOT NULL,
  `user_id` varchar(255) NOT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_kb_space_member_space_user` (`space_id`,`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `llm_usage_record` (
  `id` varchar(36) NOT NULL,
  `cache_hit` bit(1) NOT NULL,
  `completion_tokens` int NOT NULL,
  `completion_unit_price` bigint NOT NULL,
  `conversation_id` varchar(64) DEFAULT NULL,
  `cost_micros` bigint NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `error_code` varchar(64) DEFAULT NULL,
  `latency_ms` bigint NOT NULL,
  `model_id` varchar(64) NOT NULL,
  `outcome` varchar(16) NOT NULL,
  `prompt_key` varchar(64) DEFAULT NULL,
  `prompt_tokens` int NOT NULL,
  `prompt_unit_price` bigint NOT NULL,
  `prompt_version` int DEFAULT NULL,
  `route_type` varchar(16) NOT NULL,
  `scene` varchar(32) NOT NULL,
  `space_id` varchar(64) DEFAULT NULL,
  `total_tokens` int NOT NULL,
  `trace_id` varchar(64) DEFAULT NULL,
  `usage_source` varchar(16) NOT NULL,
  `user_id` varchar(64) DEFAULT NULL,
  PRIMARY KEY (`id`),
  KEY `idx_usage_created` (`created_at`),
  KEY `idx_usage_space` (`space_id`,`created_at`),
  KEY `idx_usage_model` (`model_id`,`created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `model_route_config` (
  `id` varchar(36) NOT NULL,
  `enabled` bit(1) NOT NULL,
  `fallback_models` varchar(255) DEFAULT NULL,
  `primary_model` varchar(64) NOT NULL,
  `route_key` varchar(64) NOT NULL,
  `updated_at` datetime(6) NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_route_key` (`route_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40101 SET @saved_cs_client     = @@character_set_client */;
/*!50503 SET character_set_client = utf8mb4 */;
CREATE TABLE `prompt_template` (
  `id` varchar(36) NOT NULL,
  `active` bit(1) NOT NULL,
  `content` text NOT NULL,
  `created_at` datetime(6) NOT NULL,
  `created_by` varchar(64) DEFAULT NULL,
  `description` varchar(255) DEFAULT NULL,
  `template_key` varchar(64) NOT NULL,
  `version` int NOT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_prompt_key_version` (`template_key`,`version`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;
/*!40101 SET character_set_client = @saved_cs_client */;
/*!40103 SET TIME_ZONE=@OLD_TIME_ZONE */;

/*!40101 SET SQL_MODE=@OLD_SQL_MODE */;
/*!40014 SET FOREIGN_KEY_CHECKS=@OLD_FOREIGN_KEY_CHECKS */;
/*!40014 SET UNIQUE_CHECKS=@OLD_UNIQUE_CHECKS */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40101 SET CHARACTER_SET_RESULTS=@OLD_CHARACTER_SET_RESULTS */;
/*!40101 SET COLLATION_CONNECTION=@OLD_COLLATION_CONNECTION */;
/*!40111 SET SQL_NOTES=@OLD_SQL_NOTES */;

