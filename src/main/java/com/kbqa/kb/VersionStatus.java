package com.kbqa.kb;

/**
 * 文档版本状态（D-03 冻结）。
 *
 * <p>{@code ACTIVE} 不是状态，而是 {@code kb_document.active_version_id} 指针；回滚是动作，不是状态。
 * 只有 {@link #INDEXED} 的版本可以被激活，也只有通过索引计数/ID 校验的版本才会进入这个状态。
 */
public final class VersionStatus {

    /** 已登记版本与 job，尚未解析出 chunk。 */
    public static final String UPLOADING = "UPLOADING";
    /** 文本已解析，chunk 正在落库。 */
    public static final String PARSING = "PARSING";
    /** chunk 已提交，向量写入/校验进行中。 */
    public static final String EMBEDDING = "EMBEDDING";
    /** 向量写入并通过计数/ID 校验，可被激活或作为回滚目标。 */
    public static final String INDEXED = "INDEXED";
    /** 本次索引失败或被更新的 generation 淘汰，不参与检索。 */
    public static final String FAILED = "FAILED";
    /** 迁移得到的历史 ready 版本，尚无向量核对证据（不得直接当 INDEXED）。 */
    public static final String UNVERIFIED = "UNVERIFIED";

    private VersionStatus() {
    }

    public static boolean isIndexed(String status) {
        return INDEXED.equals(status);
    }

    /** 历史值映射：小写 ready/parsing/failed（迁移用）。 */
    public static String fromLegacy(String legacy) {
        if (legacy == null) return FAILED;
        return switch (legacy) {
            case "ready" -> UNVERIFIED;
            case "parsing", "pending" -> FAILED;
            case "failed" -> FAILED;
            default -> legacy;
        };
    }
}
