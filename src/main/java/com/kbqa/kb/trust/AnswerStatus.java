package com.kbqa.kb.trust;

import java.util.Set;

/**
 * 答案可信状态与原因码（D-05 冻结，见
 * {@code docs/kbqa-optimization-v1/stages/s4-answer-trust/design/citation-validation.md}）。
 *
 * <p>状态是机器可判的：客户端不能只凭 HTTP 200 判断“答案可信”。
 */
public final class AnswerStatus {

    public static final String ANSWERED = "ANSWERED";
    public static final String CLARIFY = "CLARIFY";
    public static final String ABSTAIN = "ABSTAIN";
    public static final String CONFLICT = "CONFLICT";
    public static final String ERROR = "ERROR";

    public static final String REASON_NO_EVIDENCE = "NO_EVIDENCE";
    public static final String REASON_WRONG_PREMISE = "WRONG_PREMISE";
    public static final String REASON_MISSING_CONDITION = "MISSING_CONDITION";
    public static final String REASON_OUT_OF_SCOPE = "OUT_OF_SCOPE";
    public static final String REASON_PERMISSION_DENIED = "PERMISSION_DENIED";
    public static final String REASON_VERSION_SUPERSEDED = "VERSION_SUPERSEDED";
    public static final String REASON_UNSUPPORTED_CLAIM = "UNSUPPORTED_CLAIM";
    public static final String REASON_CONDITION_EXPANDED = "CONDITION_EXPANDED";
    public static final String REASON_MANUAL_REVIEW = "MANUAL_REVIEW";
    public static final String REASON_GENERATION_FAILED = "GENERATION_FAILED";
    public static final String REASON_VALIDATION_TIMEOUT = "VALIDATION_TIMEOUT";
    public static final String REASON_INVALID_CITATION = "INVALID_CITATION";

    public static final Set<String> ALL = Set.of(ANSWERED, CLARIFY, ABSTAIN, CONFLICT, ERROR);

    private AnswerStatus() {
    }

    public static boolean isSafeExit(String status) {
        return ABSTAIN.equals(status) || CONFLICT.equals(status) || ERROR.equals(status);
    }
}
