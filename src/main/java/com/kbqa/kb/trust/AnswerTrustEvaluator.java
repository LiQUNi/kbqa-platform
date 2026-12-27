package com.kbqa.kb.trust;

import com.kbqa.kb.RetrievedChunk;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * 答案可信判定：把引用校验（L0–L2）、claim 抽取、冲突检测汇总成机器可判状态（D-05）。
 *
 * <p>判定顺序固定，先安全退出再谈“答得好”：
 * 生成失败 → 版本被替代 → 引用非法/无权限 → 无证据 → 冲突 → claim 支持性 → ANSWERED。
 *
 * <p>不调用任何模型；同样的输入必须得到同样的状态与 claim 边（可复算）。
 */
@Component
public class AnswerTrustEvaluator {

    private static final double CLAIM_OVERLAP_THRESHOLD = 0.45;

    private final CitationValidator citationValidator;
    private final ClaimExtractor claimExtractor;
    private final ConflictDetector conflictDetector;

    public AnswerTrustEvaluator(CitationValidator citationValidator, ClaimExtractor claimExtractor,
                                ConflictDetector conflictDetector) {
        this.citationValidator = citationValidator;
        this.claimExtractor = claimExtractor;
        this.conflictDetector = conflictDetector;
    }

    public record Request(String spaceId, String userId, String question, String answer,
                          boolean generationFailed, List<RetrievedChunk> retrieved) {
    }

    public record Verdict(String status, String reason, List<ClaimEdge> claims,
                          List<CitationValidation> citations) {
    }

    public Verdict evaluate(Request request, String messageId) {
        List<RetrievedChunk> retrieved = request.retrieved() == null ? List.of() : request.retrieved();
        List<CitationValidation> citations = new ArrayList<>();
        List<RetrievedChunk> validChunks = new ArrayList<>();
        for (RetrievedChunk item : retrieved) {
            CitationValidation validation = citationValidator.validateForUser(
                    request.spaceId(), request.userId(), item);
            citations.add(validation);
            if (validation.valid()) {
                validChunks.add(item);
            }
        }

        if (request.generationFailed()) {
            return new Verdict(AnswerStatus.ERROR, AnswerStatus.REASON_GENERATION_FAILED, List.of(), citations);
        }

        Optional<CitationValidation> superseded = citations.stream()
                .filter(citation -> !citation.valid())
                .filter(citation -> ClaimEdge.FAIL_VERSION_NOT_CURRENT.equals(citation.failureCode()))
                .findFirst();
        if (superseded.isPresent()) {
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_VERSION_SUPERSEDED,
                    List.of(), citations);
        }

        Optional<CitationValidation> invalid = citations.stream()
                .filter(citation -> !citation.valid())
                .findFirst();
        if (invalid.isPresent()) {
            String reason = AnswerStatus.REASON_PERMISSION_DENIED.equals(invalid.get().failureCode())
                    ? AnswerStatus.REASON_PERMISSION_DENIED
                    : AnswerStatus.REASON_INVALID_CITATION;
            return new Verdict(AnswerStatus.ERROR, reason, List.of(), citations);
        }

        if (retrieved.isEmpty()) {
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_NO_EVIDENCE, List.of(), citations);
        }

        List<ClaimExtractor.ExtractedClaim> extracted = claimExtractor.extract(request.answer());
        if (extracted.isEmpty()) {
            // 答案没有带数字/条件的事实点（纯说明或客套）：引用通过即可视为正常回答
            return new Verdict(AnswerStatus.ANSWERED, null, List.of(), citations);
        }

        for (ClaimExtractor.ExtractedClaim claim : extracted) {
            Optional<ConflictDetector.Conflict> conflict = conflictDetector.detect(claim, validChunks);
            if (conflict.isPresent()) {
                List<ClaimEdge> edges = extracted.stream()
                        .map(item -> new ClaimEdge(item.claimId(), messageId, item.text(),
                                null, null, null, request.spaceId(), null, null,
                                ClaimEdge.UNSUPPORTED, ClaimEdge.FAIL_CONFLICT))
                        .toList();
                return new Verdict(AnswerStatus.CONFLICT, AnswerStatus.REASON_MANUAL_REVIEW, edges, citations);
            }
        }

        List<ClaimEdge> edges = new ArrayList<>();
        boolean unsupported = false;
        boolean expanded = false;
        boolean partial = false;
        for (ClaimExtractor.ExtractedClaim claim : extracted) {
            Evaluation evaluation = bestSupport(claim, validChunks);
            edges.add(toEdge(claim, evaluation, request.spaceId(), messageId));
            switch (evaluation.support()) {
                case ClaimEdge.UNSUPPORTED, ClaimEdge.NOT_LOCATED -> unsupported = true;
                case ClaimEdge.PARTIAL -> partial = true;
                default -> {
                    // SUPPORTED：条件被扩展时按“条件扩展”退出
                }
            }
            if (ClaimEdge.FAIL_CONDITION_EXPANDED.equals(evaluation.failureCode())) {
                expanded = true;
            }
        }

        if (expanded) {
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_CONDITION_EXPANDED, edges, citations);
        }
        if (unsupported) {
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_UNSUPPORTED_CLAIM, edges, citations);
        }
        if (partial) {
            return new Verdict(AnswerStatus.CLARIFY, AnswerStatus.REASON_MISSING_CONDITION, edges, citations);
        }
        return new Verdict(AnswerStatus.ANSWERED, null, edges, citations);
    }

    // ------------------------------------------------------------------ 支持性

    record Evaluation(String support, String failureCode, RetrievedChunk matched, String note) {
        static Evaluation supported(RetrievedChunk chunk, String note) {
            return new Evaluation(ClaimEdge.SUPPORTED, null, chunk, note);
        }

        static Evaluation of(String support, String failureCode, RetrievedChunk chunk) {
            return new Evaluation(support, failureCode, chunk, null);
        }
    }

    private Evaluation bestSupport(ClaimExtractor.ExtractedClaim claim, List<RetrievedChunk> chunks) {
        Evaluation best = Evaluation.of(ClaimEdge.UNSUPPORTED, ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED, null);
        int bestRank = rank(best.support());
        for (RetrievedChunk chunk : chunks) {
            Evaluation candidate = evaluateAgainst(claim, chunk);
            if (candidate == null) continue;
            if (rank(candidate.support()) > bestRank) {
                best = candidate;
                bestRank = rank(candidate.support());
            }
            if (ClaimEdge.SUPPORTED.equals(best.support()) && best.failureCode() == null) {
                return best;
            }
        }
        return best;
    }

    Evaluation evaluateAgainst(ClaimExtractor.ExtractedClaim claim, RetrievedChunk retrieved) {
        if (retrieved == null || retrieved.chunk() == null || retrieved.chunk().getContent() == null) {
            return null;
        }
        String content = retrieved.chunk().getContent();
        String normalizedContent = ClaimExtractor.normalize(content);
        Set<String> chunkNumbers = ClaimExtractor.numbersIn(content);

        if (ClaimExtractor.hasAbsoluteMarker(claim.text())
                && ClaimExtractor.hasTieredMarker(normalizedContent)
                && !chunkNumbers.isEmpty()) {
            return Evaluation.of(ClaimEdge.SUPPORTED, ClaimEdge.FAIL_CONDITION_EXPANDED, retrieved);
        }
        if (ClaimExtractor.hasConditionalPhrasing(claim.text()) && !chunkNumbers.isEmpty()) {
            return Evaluation.of(ClaimEdge.PARTIAL, AnswerStatus.REASON_MISSING_CONDITION, retrieved);
        }

        if (claim.numbers().isEmpty()) {
            Set<String> grams = ClaimExtractor.bigrams(claim.cjk());
            if (grams.isEmpty()) {
                return Evaluation.of(ClaimEdge.UNSUPPORTED, ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED, null);
            }
            long hit = grams.stream().filter(normalizedContent::contains).count();
            double ratio = hit / (double) grams.size();
            return ratio >= CLAIM_OVERLAP_THRESHOLD
                    ? Evaluation.supported(retrieved, "text-overlap=" + String.format("%.2f", ratio))
                    : Evaluation.of(ClaimEdge.UNSUPPORTED, ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED, null);
        }

        Set<String> present = new LinkedHashSet<>(claim.numbers());
        present.retainAll(chunkNumbers);
        if (present.size() == claim.numbers().size()) {
            return Evaluation.supported(retrieved, "numbers-all-present");
        }
        Set<String> missing = new LinkedHashSet<>(claim.numbers());
        missing.removeAll(chunkNumbers);
        // 算术推导只在“原文是倍数/累计型规则”时成立，避免把无关数字的整数倍当作支持
        if (isDerivationContext(normalizedContent)
                && missing.stream().allMatch(number -> isMultipleOfPresent(number, chunkNumbers))) {
            return Evaluation.supported(retrieved, "derived-arithmetic");
        }
        if (present.isEmpty()) {
            return Evaluation.of(ClaimEdge.UNSUPPORTED, ClaimEdge.FAIL_NUMBER_MISMATCH, null);
        }
        return Evaluation.of(ClaimEdge.NOT_LOCATED, ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED, null);
    }

    private static boolean isDerivationContext(String normalizedContent) {
        return normalizedContent.contains("每满") || normalizedContent.contains("累计")
                || normalizedContent.contains("起赔");
    }

    /** 缺失数字是否可由原文基数整数倍推导（2–12 倍，且单位一致）。 */
    private boolean isMultipleOfPresent(String missing, Set<String> present) {
        Double target = numericPart(missing);
        String targetUnit = ConflictDetector.unit(missing);
        if (target == null) return false;
        for (String candidate : present) {
            Double base = numericPart(candidate);
            if (base == null || base == 0) continue;
            if (!Objects.equals(targetUnit, ConflictDetector.unit(candidate))) continue;
            double ratio = target / base;
            if (ratio >= 2 && ratio <= 12 && Math.abs(ratio - Math.rint(ratio)) < 1e-9) {
                return true;
            }
        }
        return false;
    }

    private static Double numericPart(String token) {
        String digits = token.replaceAll("[^0-9.]", "");
        if (digits.isBlank()) return null;
        try {
            return Double.parseDouble(digits);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private ClaimEdge toEdge(ClaimExtractor.ExtractedClaim claim, Evaluation evaluation,
                             String spaceId, String messageId) {
        RetrievedChunk chunk = evaluation.matched();
        Integer charStart = chunk == null ? null : chunk.chunk().getCharStart();
        Integer charEnd = chunk == null ? null : chunk.chunk().getCharEnd();
        return new ClaimEdge(claim.claimId(), messageId, claim.text(),
                chunk == null ? null : chunk.chunk().getId(),
                chunk == null ? null : chunk.chunk().getVersionId(),
                chunk == null ? null : chunk.chunk().getDocumentId(),
                spaceId, charStart, charEnd,
                evaluation.support(), evaluation.failureCode());
    }

    private static int rank(String support) {
        return switch (support) {
            case ClaimEdge.SUPPORTED -> 4;
            case ClaimEdge.PARTIAL -> 3;
            case ClaimEdge.NOT_LOCATED -> 2;
            default -> 1;
        };
    }
}
