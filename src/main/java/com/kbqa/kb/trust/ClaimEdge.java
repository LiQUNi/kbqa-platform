package com.kbqa.kb.trust;

/**
 * 一条 claim 与一条证据的关联边（服务端结构化记录，不接受客户端声明）。
 *
 * @param claimId     message 内唯一
 * @param messageId   助手消息 ID
 * @param text        claim 原文
 * @param chunkId     支持的 chunk；无法定位时为 null
 * @param versionId   证据版本
 * @param documentId  证据文档
 * @param spaceId     空间
 * @param charStart   原文区间起点（chunk 无定位字段时为 null）
 * @param charEnd     原文区间终点
 * @param support     SUPPORTED / UNSUPPORTED / PARTIAL / NOT_LOCATED
 * @param failureCode 失败原因码（成功时为 null）
 */
public record ClaimEdge(String claimId, String messageId, String text, String chunkId, String versionId,
                        String documentId, String spaceId, Integer charStart, Integer charEnd,
                        String support, String failureCode) {

    public static final String SUPPORTED = "SUPPORTED";
    public static final String UNSUPPORTED = "UNSUPPORTED";
    public static final String PARTIAL = "PARTIAL";
    public static final String NOT_LOCATED = "NOT_LOCATED";

    public static final String FAIL_CHUNK_NOT_FOUND = "CHUNK_NOT_FOUND";
    public static final String FAIL_VERSION_NOT_CURRENT = "VERSION_NOT_CURRENT";
    public static final String FAIL_SPACE_MISMATCH = "SPACE_MISMATCH";
    public static final String FAIL_ORIGINAL_NOT_LOCATED = "ORIGINAL_NOT_LOCATED";
    public static final String FAIL_NUMBER_MISMATCH = "NUMBER_MISMATCH";
    public static final String FAIL_CONDITION_EXPANDED = "CONDITION_EXPANDED";
    public static final String FAIL_CONFLICT = "CONFLICT";

    public boolean passed() {
        return SUPPORTED.equals(support);
    }
}
