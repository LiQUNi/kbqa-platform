package com.kbqa.kb.retrieval;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 切分策略选择（D-04 冻结）：默认 {@code legacy}，保证既有版本与 S1 基线可复跑；
 * {@code structural} 为 S3 的可配置候选，只影响新上传版本。
 */
@Configuration
public class ChunkingConfig {

    private static final Logger log = LoggerFactory.getLogger(ChunkingConfig.class);

    @Bean
    public ChunkingStrategy chunkingStrategy(@Value("${agent.kb.chunking:legacy}") String mode) {
        String normalized = mode == null ? "legacy" : mode.trim().toLowerCase();
        return switch (normalized) {
            case "legacy" -> new LegacyWindowChunker();
            case "structural" -> new StructuralChunker();
            default -> throw new IllegalStateException("未知的切分策略 agent.kb.chunking=" + mode
                    + "（可选 legacy|structural）");
        };
    }

    /** 启动时打印一次，便于把运行实例与证据里的策略名对应起来。 */
    @Bean
    public org.springframework.boot.ApplicationRunner chunkingModeReporter(ChunkingStrategy strategy) {
        return args -> log.info("知识库切分策略：{}", strategy.name());
    }
}
