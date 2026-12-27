package com.kbqa.gateway;

/**
 * 配额超限。它必须是"可机器判定"的失败：调用方据此返回明确错误，而不是伪装成模型故障。
 */
public class QuotaExceededException extends RuntimeException {

    private final String scope;

    public QuotaExceededException(String scope, String message) {
        super(message);
        this.scope = scope;
    }

    public String getScope() {
        return scope;
    }
}
