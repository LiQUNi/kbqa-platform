package com.kbqa.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 启动时检查平台鉴权与 JWT 密钥是否仍为默认值或过短。
 *
 * <p>默认只告警，避免影响本地开发；设置 {@code ENFORCE_STRONG_SECRETS=true} 后直接拒绝启动。
 * 这样既保留“零配置本地运行”，又能在公开部署时强制使用强密钥。
 */
@Component
public class SecretsStartupValidator {

    private static final Logger log = LoggerFactory.getLogger(SecretsStartupValidator.class);

    static final String DEFAULT_API_KEY = "dev-key-change-in-production";
    static final String DEFAULT_JWT_SECRET = "default-jwt-secret-change-in-production-at-least-32-chars";
    private static final int MIN_API_KEY_LENGTH = 16;
    private static final int MIN_JWT_SECRET_LENGTH = 32;

    @Value("${agent.security.api-key:" + DEFAULT_API_KEY + "}")
    private String apiKey;

    @Value("${agent.security.jwt-secret:" + DEFAULT_JWT_SECRET + "}")
    private String jwtSecret;

    @Value("${agent.security.enforce-strong-secrets:false}")
    private boolean enforceStrongSecrets;

    @PostConstruct
    public void validate() {
        List<String> problems = new ArrayList<>();
        if (apiKey == null || apiKey.isBlank() || DEFAULT_API_KEY.equals(apiKey)) {
            problems.add("AGENT_API_KEY 仍为默认值");
        } else if (apiKey.length() < MIN_API_KEY_LENGTH) {
            problems.add("AGENT_API_KEY 长度小于 " + MIN_API_KEY_LENGTH);
        }
        if (jwtSecret == null || jwtSecret.isBlank() || DEFAULT_JWT_SECRET.equals(jwtSecret)) {
            problems.add("JWT_SECRET 仍为默认值");
        } else if (jwtSecret.length() < MIN_JWT_SECRET_LENGTH) {
            problems.add("JWT_SECRET 长度小于 " + MIN_JWT_SECRET_LENGTH);
        }

        if (problems.isEmpty()) {
            log.info("密钥自检通过：AGENT_API_KEY 与 JWT_SECRET 均非默认值");
            return;
        }

        String message = "密钥自检未通过：" + String.join("；", problems);
        if (enforceStrongSecrets) {
            throw new IllegalStateException(message
                    + "。请修改 .env 后重启，或设置 ENFORCE_STRONG_SECRETS=false 仅告警。");
        }
        log.warn("{}。本地开发可继续，但公开部署前必须修改。", message);
    }
}
