package com.kbqa.kb.trust;

/**
 * 单条引用的校验结果（L0–L2）。
 *
 * @param chunkId   被引用的 chunk
 * @param versionId 被引用的版本
 * @param valid     是否存在、当前、且请求用户可读
 * @param failureCode 失败原因码（成功时为 null）
 */
public record CitationValidation(String chunkId, String versionId, boolean valid, String failureCode) {

    public static final String PASS = "PASS";

    public static CitationValidation ok(String chunkId, String versionId) {
        return new CitationValidation(chunkId, versionId, true, null);
    }

    public static CitationValidation fail(String chunkId, String versionId, String failureCode) {
        return new CitationValidation(chunkId, versionId, false, failureCode);
    }

    public String validation() {
        return valid ? PASS : "FAIL";
    }
}
