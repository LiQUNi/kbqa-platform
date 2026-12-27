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

        if (QuestionPremiseClassifier.isOutOfScope(request.question())) {
            // 超范围请求（执行退款/改单、查个人订单、与政策知识问答无关的主题）即使检索到了相似政策也不作答；
            // 必须放在“无证据”之前，否则无检索结果时会被误标成 NO_EVIDENCE。
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_OUT_OF_SCOPE, List.of(), citations);
        }

        if (retrieved.isEmpty()) {
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_NO_EVIDENCE, List.of(), citations);
        }

        if (QuestionPremiseClassifier.detectWrongPremise(request.question(), validChunks).isPresent()) {
            // 确认式问题里的阈值前提与知识库门槛冲突（如“48 小时以上免费”而现行原文是 72 小时及以上）
            return new Verdict(AnswerStatus.ABSTAIN, AnswerStatus.REASON_WRONG_PREMISE, List.of(), citations);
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
        if (hasInvalidRange(retrieved.chunk())) {
            // 原文区间不合法（负起点、终点小于起点、与内容长度不一致）时不能作为定位依据，安全退出
            return Evaluation.of(ClaimEdge.NOT_LOCATED, ClaimEdge.FAIL_ORIGINAL_NOT_LOCATED, retrieved);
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
        Integer[] range = evidenceRange(claim, chunk);
        return new ClaimEdge(claim.claimId(), messageId, claim.text(),
                chunk == null ? null : chunk.chunk().getId(),
                chunk == null ? null : chunk.chunk().getVersionId(),
                chunk == null ? null : chunk.chunk().getDocumentId(),
                spaceId, range[0], range[1],
                evaluation.support(), evaluation.failureCode());
    }

    /**
     * 区间字段是否不合法：起点为负、终点不大于起点、或与 chunk 内容长度不一致。
     * 两者都为 null（历史 chunk 未记录定位字段）不算不合法，但也无法给出原文区间（不编造）。
     */
    private static boolean hasInvalidRange(com.kbqa.kb.entity.Chunk chunk) {
        Integer start = chunk.getCharStart();
        Integer end = chunk.getCharEnd();
        if (start == null && end == null) {
            return false;
        }
        if (start == null || end == null) {
            return true;
        }
        if (start < 0 || end <= start) {
            return true;
        }
        String content = chunk.getContent();
        return content != null && !content.isEmpty() && end - start != content.length();
    }

    /**
     * claim 证据在原文中的字符区间：chunk 的原文起点 + claim 命中片段在 chunk 文本中的局部区间。
     * 无数字的文本类 claim 取整个 chunk 区间；chunk 缺定位字段或区间不合法时返回 null（不编造）。
     */
    private static Integer[] evidenceRange(ClaimExtractor.ExtractedClaim claim, RetrievedChunk retrieved) {
        if (retrieved == null || retrieved.chunk() == null) {
            return new Integer[]{null, null};
        }
        com.kbqa.kb.entity.Chunk chunk = retrieved.chunk();
        String content = chunk.getContent();
        if (content == null || content.isEmpty() || hasInvalidRange(chunk)) {
            return new Integer[]{null, null};
        }
        Integer base = chunk.getCharStart();
        Integer chunkEnd = chunk.getCharEnd();
        if (base == null || chunkEnd == null) {
            return new Integer[]{null, null};
        }
        int[] local = localSpan(claim, content);
        int start = base + local[0];
        int end = base + local[1];
        if (start < base || end > chunkEnd || end <= start) {
            return new Integer[]{null, null};
        }
        return new Integer[]{start, end};
    }

    /** claim 命中片段在 chunk 文本中的局部区间 [start, end)；未命中任何数字时取整段。 */
    private static int[] localSpan(ClaimExtractor.ExtractedClaim claim, String content) {
        if (claim.numbers().isEmpty()) {
            return new int[]{0, content.length()};
        }
        int min = Integer.MAX_VALUE;
        int max = -1;
        for (String token : claim.numbers()) {
            java.util.regex.Pattern pattern = tokenPattern(token);
            if (pattern == null) {
                continue;
            }
            java.util.regex.Matcher matcher = pattern.matcher(content);
            // 只取每个数字的首次出现：同一数字在 chunk 里可能出现多次（如 72 小时出现在两档规则），
            // 若取所有出现会把中间无关档位一起框进来，反而失真。
            if (matcher.find()) {
                min = Math.min(min, matcher.start());
                max = Math.max(max, matcher.end());
            }
        }
        if (max <= min) {
            return new int[]{0, content.length()};
        }
        return new int[]{min, max};
    }

    private static java.util.regex.Pattern tokenPattern(String token) {
        if (token == null || token.isBlank()) {
            return null;
        }
        String normalized = ClaimExtractor.normalize(token);
        String digits = normalized.replaceAll("[^0-9.:]", "");
        String unit = normalized.replaceAll("[0-9.:]", "");
        if (digits.isEmpty()) {
            return null;
        }
        if (normalized.contains(":") && unit.isEmpty()) {
            return java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(normalized));
        }
        String regex = java.util.regex.Pattern.quote(digits) + "\\s*" + java.util.regex.Pattern.quote(unit);
        return java.util.regex.Pattern.compile(regex);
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
