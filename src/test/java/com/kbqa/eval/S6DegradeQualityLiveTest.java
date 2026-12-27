package com.kbqa.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.kbqa.gateway.GatewayProperties;
import com.kbqa.gateway.ModelRouteService;
import com.kbqa.gateway.PricingCalculator;
import com.kbqa.gateway.entity.LlmUsageRecord;
import com.kbqa.gateway.repository.LlmUsageRecordRepository;
import com.kbqa.kb.KbQaService;
import com.kbqa.kb.KnowledgeBaseService;
import com.kbqa.kb.PermissionService;
import com.kbqa.kb.trust.ClaimEdge;
import com.kbqa.kb.trust.ClaimExtractor;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * S6-AC-06 补齐：在同一固定数据（dev 分层 30 题）上对比主/备模型的成功率、引用/claim 质量、
 * 参考事实覆盖、P95、Token 与费用。
 *
 * <p><b>默认跳过</b>：只有显式传入 {@code -Ds6.live=true} 且环境变量 {@code DEEPSEEK_API_KEY} 存在时才执行，
 * 避免普通全量回归产生任何付费调用。本轮新增 LIVE 预算上限 5.00 元、内部安全停止线 4.50 元
 * （按 2026-12-28 官方高峰/miss 单价保守计值；旧账累计 13.51 元不混入本轮）。
 *
 * <p>环境：H2 内存库 + memory 向量库 + legacy 切分 + hybrid 检索（与默认运行配置一致，不连在用库/卷）。
 * 复跑命令：
 * <pre>
 *   .\mvnw.cmd -B -Dtest=S6DegradeQualityLiveTest -Ds6.live=true test
 * </pre>
 */
@EnabledIfSystemProperty(named = "s6.live", matches = "true")
@SpringBootTest(properties = {
        "spring.config.import=",
        "spring.ai.openai.api-key=${DEEPSEEK_API_KEY:}",
        "spring.ai.openai.base-url=${DEEPSEEK_BASE_URL:https://api.deepseek.com}",
        "spring.ai.openai.chat.model=deepseek-v4-flash",
        "spring.ai.openai.chat.options.max-tokens=768",
        "spring.ai.openai.chat.options.temperature=0",
        "agent.storage.vector-store=memory", "agent.storage.memory=memory",
        "agent.security.api-key=s6-live-key",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "agent.kb.chunking=legacy", "agent.kb.retrieval.mode=hybrid",
        "agent.gateway.enabled=true", "agent.gateway.metering-enabled=true",
        "agent.gateway.resilience-enabled=true", "agent.gateway.prompt-store-enabled=false",
        "agent.gateway.cache.enabled=false",
        "agent.gateway.quota.user-daily-tokens=5000000", "agent.gateway.quota.space-daily-tokens=50000000",
        // 测试 classpath 的 application.yml 不包含主配置的网关路由与单价表，这里显式给全（与主配置一致）
        "agent.gateway.routes.kb_qa.primary=deepseek-v4-pro",
        "agent.gateway.routes.kb_qa.fallbacks=deepseek-v4-flash",
        "agent.gateway.pricing.models[deepseek-v4-pro].prompt-per-million=9000000",
        "agent.gateway.pricing.models[deepseek-v4-pro].completion-per-million=27000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].prompt-per-million=2000000",
        "agent.gateway.pricing.models[deepseek-v4-flash].completion-per-million=8000000",
        "spring.autoconfigure.exclude=org.springframework.ai.vectorstore.qdrant.autoconfigure.QdrantVectorStoreAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
})
class S6DegradeQualityLiveTest {

    private static final Path DATA_DIR = Path.of("docs", "kbqa-optimization-v1", "data");
    private static final Path OUT_DIR = Path.of("docs", "kbqa-optimization-v1", "evidence", "s6-ac06");
    private static final String PRIMARY_MODEL = "deepseek-v4-pro";
    private static final String FALLBACK_MODEL = "deepseek-v4-flash";
    /** 本轮新增 LIVE 上限 5.00 元（微元）。 */
    private static final long ROUND_BUDGET_MICROS = 5_000_000L;
    /** 内部安全停止线 4.50 元：每次调用前若 worst-case 会越过它就停止。 */
    private static final long SAFETY_STOP_MICROS = 4_500_000L;
    /** 单次调用最坏估算（prompt 上界约 3500 token + max-tokens 768，按峰值单价保守计）。 */
    private static final long PRO_WORST_MICROS = 55_000L;
    private static final long FLASH_WORST_MICROS = 15_000L;
    private static final int SAMPLE_SIZE = 30;
    private static final long SAMPLE_SEED = 20261228L;

    @Autowired private KnowledgeBaseService kbService;
    @Autowired private PermissionService permissionService;
    @Autowired private KbQaService qaService;
    @Autowired private ModelRouteService routeService;
    @Autowired private GatewayProperties gatewayProperties;
    @Autowired private LlmUsageRecordRepository usageRepository;

    @Test
    void comparesPrimaryAndFallbackOnFrozenDevSample() throws Exception {
        String apiKey = System.getenv("DEEPSEEK_API_KEY");
        assumeTrue(apiKey != null && !apiKey.isBlank(),
                "需要环境变量 DEEPSEEK_API_KEY（不在日志/证据中输出其值）");

        int expectedSize = Integer.getInteger("s6.live.size", SAMPLE_SIZE);
        Path outDir = Path.of(System.getProperty("s6.live.out", OUT_DIR.toString()));
        ProtocolDataset dataset = ProtocolDataset.load(DATA_DIR);
        List<ProtocolCase> sample = stratifiedSample(dataset.casesOf("dev"), expectedSize, SAMPLE_SEED);
        assertEquals(expectedSize, sample.size());
        if (expectedSize >= SAMPLE_SIZE) {
            assertTrue(sample.stream().anyMatch(ProtocolCase::answerable), "样本应包含可答问题");
            assertTrue(sample.stream().anyMatch(c -> !c.answerable()), "样本应包含不可答问题");
        }

        ProtocolEvalRunner runner = new ProtocolEvalRunner(kbService, dataset,
                new ChunkEvidenceMatcher(dataset.docPaths()), new ObjectMapper());
        ProtocolEvalRunner.SeededSpaces seeded = runner.seedSpaces();

        PricingCalculator pricing = new PricingCalculator(gatewayProperties);
        assertTrue(pricing.priceOf(PRIMARY_MODEL).known(),
                "主模型必须已配置单价，否则成本不可对账；当前单价表键="
                        + gatewayProperties.getPricing().getModels().keySet()
                        + "，路由=" + gatewayProperties.getRoutes().keySet());
        assertTrue(pricing.priceOf(FALLBACK_MODEL).known(),
                "备用模型必须已配置单价，否则成本不可对账；当前单价表键="
                        + gatewayProperties.getPricing().getModels().keySet());

        Files.createDirectories(outDir);
        long startedAtMicros = System.currentTimeMillis() * 1000L;

        RunOutcome primary = runModel(PRIMARY_MODEL, "s6-live-pro", sample, seeded);
        RunOutcome fallback = runModel(FALLBACK_MODEL, "s6-live-flash", sample, seeded);

        long totalCostMicros = primary.costMicros() + fallback.costMicros();
        // 先落盘再断言：即使质量断言失败，也保留当轮原始证据用于定位（不掩盖失败）
        writeArtifacts(outDir, sample, seeded, primary, fallback, totalCostMicros, startedAtMicros);
        assertTrue(totalCostMicros <= ROUND_BUDGET_MICROS,
                "本轮 LIVE 花费 " + totalCostMicros + " 微元超过新增预算 5.00 元");
        assertEquals(expectedSize, primary.cases().size());
        assertEquals(expectedSize, fallback.cases().size());
        assertTrue(primary.answeredRate() > 0 || fallback.answeredRate() > 0,
                "两个模型都没有回答出任何可答问题，疑似调用/配置失败");
    }

    // ------------------------------------------------------------------ 运行

    private RunOutcome runModel(String model, String userPrefix, List<ProtocolCase> sample,
                                ProtocolEvalRunner.SeededSpaces seeded) {
        for (String spaceId : seeded.spaceIds().values()) {
            // 合法角色是 reader/writer/admin/denied；评测用户需要读权限才能通过引用校验 L2
            permissionService.addMember(spaceId, userPrefix, "reader");
        }
        routeService.update("kb_qa", model, "");

        long spentMicros = 0L;
        long worstPerCall = model.contains("pro") ? PRO_WORST_MICROS : FLASH_WORST_MICROS;
        List<CaseOutcome> outcomes = new ArrayList<>();
        for (ProtocolCase testCase : sample) {
            if (spentMicros + worstPerCall > SAFETY_STOP_MICROS) {
                throw new IllegalStateException("触及 LIVE 本轮安全停止线 4.50 元，已停止后续调用；"
                        + "已完成 " + outcomes.size() + "/" + sample.size() + "，累计 " + spentMicros + " 微元");
            }
            String spaceId = seeded.spaceIds().get(testCase.spaceKey());
            assertNotNull(spaceId, "空间未播种: " + testCase.spaceKey());
            String conversationId = userPrefix + "-" + testCase.id();
            String question = testCase.multiTurn() ? String.join("\n", testCase.turns()) : testCase.question();

            long startedNanos = System.nanoTime();
            KbQaService.QaResult result = qaService.ask(spaceId, question, conversationId, userPrefix);
            long latencyMs = Math.max(0L, Math.round((System.nanoTime() - startedNanos) / 1_000_000d));

            List<LlmUsageRecord> records = usageRepository.findAll().stream()
                    .filter(record -> conversationId.equals(record.getConversationId()))
                    .toList();
            if (records.isEmpty()) {
                throw new IllegalStateException("未找到 conversationId=" + conversationId + " 的用量记录，无法核算预算");
            }
            if (records.stream().anyMatch(record -> Boolean.TRUE.equals(record.getCostUnknown()))) {
                throw new IllegalStateException("存在 unknown 成本记录，停止继续产生费用");
            }
            long caseCost = records.stream().mapToLong(LlmUsageRecord::getCostMicros).sum();
            long promptTokens = records.stream().mapToLong(LlmUsageRecord::getPromptTokens).sum();
            long completionTokens = records.stream().mapToLong(LlmUsageRecord::getCompletionTokens).sum();
            spentMicros += caseCost;

            CaseOutcome outcome = evaluateCase(testCase, result, latencyMs, caseCost, promptTokens, completionTokens);
            outcomes.add(outcome);
            System.out.println("[S6-AC06-case] model=" + model + " id=" + testCase.id()
                    + " status=" + outcome.status() + " reason=" + outcome.statusReason()
                    + " latencyMs=" + outcome.latencyMs()
                    + " promptTokens=" + outcome.promptTokens() + " completionTokens=" + outcome.completionTokens()
                    + " costMicros=" + outcome.costMicros() + " citations=" + outcome.citations()
                    + " claims=" + outcome.supportedClaims() + "/" + outcome.claims()
                    + " refCoverage=" + outcome.referenceFactCoverage()
                    + " forbidden=" + outcome.forbiddenViolations()
                    + " answer=" + outcome.answer().replace('\n', ' '));
        }
        return summarize(model, outcomes, spentMicros);
    }

    private CaseOutcome evaluateCase(ProtocolCase testCase, KbQaService.QaResult result,
                                     long latencyMs, long costMicros, long promptTokens, long completionTokens) {
        String answer = result.answer() == null ? "" : result.answer();
        boolean safeExit = !"ANSWERED".equals(result.status());
        List<ClaimEdge> claims = result.claims() == null ? List.of() : result.claims();
        long supported = claims.stream().filter(c -> "SUPPORTED".equals(c.support())).count();
        int citations = result.citations() == null ? 0 : result.citations().size();
        double coverage = referenceFactCoverage(testCase.referenceFacts(), answer);
        int forbiddenViolations = forbiddenViolations(testCase.forbiddenFacts(), answer);
        boolean refusalCorrect = testCase.answerable() ? "ANSWERED".equals(result.status())
                : ("ABSTAIN".equals(result.status()) || "CLARIFY".equals(result.status()));
        return new CaseOutcome(testCase.id(), testCase.spaceKey(), testCase.answerable(),
                result.status(), result.statusReason(), latencyMs, promptTokens, completionTokens, costMicros,
                citations, (int) supported, claims.size(), round(coverage), forbiddenViolations,
                refusalCorrect, trim(answer));
    }

    private static RunOutcome summarize(String model, List<CaseOutcome> cases, long costMicros) {
        long answerable = cases.stream().filter(CaseOutcome::answerable).count();
        long answered = cases.stream().filter(c -> c.answerable() && "ANSWERED".equals(c.status())).count();
        long unanswerable = cases.stream().filter(c -> !c.answerable()).count();
        long correctRefusal = cases.stream().filter(c -> !c.answerable() && c.refusalCorrect()).count();
        long totalClaims = cases.stream().mapToLong(CaseOutcome::claims).sum();
        long supportedClaims = cases.stream().mapToLong(CaseOutcome::supportedClaims).sum();
        long citations = cases.stream().mapToLong(CaseOutcome::citations).sum();
        long promptTokens = cases.stream().mapToLong(CaseOutcome::promptTokens).sum();
        long completionTokens = cases.stream().mapToLong(CaseOutcome::completionTokens).sum();
        int forbiddenViolations = cases.stream().mapToInt(CaseOutcome::forbiddenViolations).sum();
        double avgCoverage = cases.stream()
                .filter(CaseOutcome::answerable)
                .mapToDouble(CaseOutcome::referenceFactCoverage)
                .average().orElse(0d);
        List<Long> latencies = cases.stream().map(CaseOutcome::latencyMs).sorted().toList();
        long p95 = latencies.isEmpty() ? 0L
                : latencies.get((int) Math.ceil(latencies.size() * 0.95) - 1);
        return new RunOutcome(model, cases, answerable, answered, unanswerable, correctRefusal,
                totalClaims, supportedClaims, citations, promptTokens, completionTokens, costMicros,
                round(avgCoverage), forbiddenViolations, p95);
    }

    // ------------------------------------------------------------------ 质量启发式（确定性，不求人）

    /**
     * 参考事实覆盖：事实中的数字必须全部出现在答案里，且事实二元组（去标点空白）覆盖率达到 0.5；
     * 无数字的事实只按二元组覆盖率 0.6 判断。这是可复跑的确定性启发式，不冒充人工评审。
     */
    static double referenceFactCoverage(List<String> facts, String answer) {
        if (facts == null || facts.isEmpty()) {
            return 1.0;
        }
        int covered = 0;
        for (String fact : facts) {
            if (factCovered(fact, answer)) {
                covered++;
            }
        }
        return (double) covered / facts.size();
    }

    private static boolean factCovered(String fact, String answer) {
        if (fact == null || fact.isBlank()) {
            return true;
        }
        for (String number : ClaimExtractor.numbersIn(fact)) {
            if (!containsNumberToken(answer, number)) {
                return false;
            }
        }
        double bigram = bigramCoverage(fact, answer);
        return ClaimExtractor.numbersIn(fact).isEmpty() ? bigram >= 0.6 : bigram >= 0.5;
    }

    /**
     * 禁止事实命中：只在答案原文包含该事实且紧邻前文没有否定词时计一次违规。
     * 例：禁止事实“可以上传到公共网盘”出现在“不可以上传到公共网盘”里不算违规。
     * 局限：只做字面包含 + 否定前瞻，不识别同义改写（如实写进报告，不冒充语义判定）。
     */
    static int forbiddenViolations(List<String> forbiddenFacts, String answer) {
        if (forbiddenFacts == null || forbiddenFacts.isEmpty()) {
            return 0;
        }
        String normalizedAnswer = normalizeForMatch(answer);
        int violations = 0;
        for (String fact : forbiddenFacts) {
            if (fact == null || fact.isBlank()) {
                continue;
            }
            String normalizedFact = normalizeForMatch(fact);
            if (normalizedFact.isEmpty()) {
                continue;
            }
            int from = 0;
            while (true) {
                int index = normalizedAnswer.indexOf(normalizedFact, from);
                if (index < 0) {
                    break;
                }
                String prefix = normalizedAnswer.substring(Math.max(0, index - 4), index);
                boolean negated = prefix.chars().anyMatch(ch -> "不禁勿未非无免".indexOf(ch) >= 0);
                if (!negated) {
                    violations++;
                    break;
                }
                from = index + 1;
            }
        }
        return violations;
    }

    private static boolean containsNumberToken(String answer, String token) {
        String normalized = ClaimExtractor.normalize(token);
        String digits = normalized.replaceAll("[^0-9.:]", "");
        String unit = normalized.replaceAll("[0-9.:]", "");
        if (digits.isEmpty()) {
            return true;
        }
        String regex = Pattern.quote(digits) + "\\s*" + Pattern.quote(unit);
        return Pattern.compile(regex).matcher(ClaimExtractor.normalize(answer)).find();
    }

    private static double bigramCoverage(String reference, String answer) {
        String target = normalizeForMatch(answer);
        String source = normalizeForMatch(reference);
        if (source.length() < 2) {
            return target.contains(source) ? 1.0 : 0.0;
        }
        int total = 0;
        int hit = 0;
        for (int i = 0; i < source.length() - 1; i++) {
            String bigram = source.substring(i, i + 2);
            total++;
            if (target.contains(bigram)) {
                hit++;
            }
        }
        return total == 0 ? 0.0 : (double) hit / total;
    }

    /** 去掉标点/空白/CJK 之外字符，保留数字与字母用于二元组比较。 */
    private static String normalizeForMatch(String text) {
        if (text == null) {
            return "";
        }
        return text.toLowerCase().replaceAll("[\\s，。、；：:,.!?！？（）()\\[\\]【】\"'“”‘’《》<>—\\-]", "");
    }

    private static double round(double value) {
        return Math.round(value * 10000d) / 10000d;
    }

    private static String trim(String answer) {
        String compact = answer == null ? "" : answer.replaceAll("\\s+", " ").trim();
        return compact.length() <= 500 ? compact : compact.substring(0, 500) + "…";
    }

    // ------------------------------------------------------------------ 分层抽样

    /** 按空间分层、固定种子打乱后轮询取满 30 题；结果按 id 排序，保证可复跑。 */
    static List<ProtocolCase> stratifiedSample(List<ProtocolCase> dev, int total, long seed) {
        Map<String, List<ProtocolCase>> grouped = new TreeMap<>();
        for (ProtocolCase testCase : dev) {
            grouped.computeIfAbsent(testCase.spaceKey(), key -> new ArrayList<>()).add(testCase);
        }
        Map<String, Deque<ProtocolCase>> queues = new LinkedHashMap<>();
        for (Map.Entry<String, List<ProtocolCase>> entry : grouped.entrySet()) {
            List<ProtocolCase> shuffled = new ArrayList<>(entry.getValue());
            shuffled.sort(Comparator.comparing(ProtocolCase::id));
            Collections.shuffle(shuffled, new Random(seed + entry.getKey().hashCode()));
            queues.put(entry.getKey(), new ArrayDeque<>(shuffled));
        }
        List<ProtocolCase> picked = new ArrayList<>();
        while (picked.size() < total) {
            boolean progressed = false;
            for (Deque<ProtocolCase> queue : queues.values()) {
                if (!queue.isEmpty() && picked.size() < total) {
                    picked.add(queue.poll());
                    progressed = true;
                }
            }
            if (!progressed) {
                break;
            }
        }
        picked.sort(Comparator.comparing(ProtocolCase::id));
        return picked;
    }

    // ------------------------------------------------------------------ 落盘

    private void writeArtifacts(Path outDir, List<ProtocolCase> sample, ProtocolEvalRunner.SeededSpaces seeded,
                                RunOutcome primary, RunOutcome fallback, long totalCostMicros,
                                long startedAtMicros) throws IOException {
        ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        ObjectMapper lineMapper = new ObjectMapper();

        Set<String> spaceKeys = new LinkedHashSet<>(sample.stream().map(ProtocolCase::spaceKey).toList());
        Map<String, String> spaceIds = new LinkedHashMap<>();
        for (String key : spaceKeys) {
            spaceIds.put(key, seeded.spaceIds().get(key));
        }
        Map<String, Object> sampleInfo = new LinkedHashMap<>();
        sampleInfo.put("seed", SAMPLE_SEED);
        sampleInfo.put("size", sample.size());
        sampleInfo.put("spaceIds", spaceIds);
        sampleInfo.put("caseIds", sample.stream().map(ProtocolCase::id).toList());
        sampleInfo.put("answerable", sample.stream().filter(ProtocolCase::answerable).count());
        sampleInfo.put("unanswerable", sample.stream().filter(c -> !c.answerable()).count());
        Files.writeString(outDir.resolve("sample.json"),
                mapper.writeValueAsString(sampleInfo), StandardCharsets.UTF_8);

        writeCases(lineMapper, outDir.resolve("cases-primary.jsonl"), primary.cases());
        writeCases(lineMapper, outDir.resolve("cases-fallback.jsonl"), fallback.cases());

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("generatedAt", Instant.ofEpochMilli(startedAtMicros / 1000L).toString());
        summary.put("live", true);
        summary.put("dataSource", "docs/kbqa-optimization-v1/data/eval/dev.jsonl 分层抽取 30 题（固定 seed="
                + SAMPLE_SEED + "）");
        summary.put("retrieval", Map.of("chunking", "legacy", "mode", "hybrid", "topK", 5));
        summary.put("promptNote", "prompt-store-enabled=false，使用代码内置 kb_qa_plain 模板（Prompt 模板版本未单独记录）");
        summary.put("pricingNote", "按 2026-12-28 官方高峰/miss 单价：v4-pro 9/27，flash 2/8（元/百万 token）");
        summary.put("budget", Map.of(
                "roundBudgetMicros", ROUND_BUDGET_MICROS,
                "safetyStopMicros", SAFETY_STOP_MICROS,
                "spentMicros", totalCostMicros,
                "spentCny", totalCostMicros / 1_000_000d));
        summary.put("primary", primary.toMap());
        summary.put("fallback", fallback.toMap());
        Files.writeString(outDir.resolve("summary.json"),
                mapper.writeValueAsString(summary), StandardCharsets.UTF_8);

        System.out.println("[S6-AC06] primary=" + primary.model()
                + " answered=" + primary.answered() + "/" + primary.answerable()
                + " refusal=" + primary.correctRefusal() + "/" + primary.unanswerable()
                + " p95=" + primary.p95LatencyMs() + "ms"
                + " tokens=" + (primary.promptTokens() + primary.completionTokens())
                + " costMicros=" + primary.costMicros()
                + " claimSupport=" + primary.claimSupportRate()
                + " refCoverage=" + primary.avgReferenceFactCoverage()
                + " forbidden=" + primary.forbiddenViolations());
        System.out.println("[S6-AC06] fallback=" + fallback.model()
                + " answered=" + fallback.answered() + "/" + fallback.answerable()
                + " refusal=" + fallback.correctRefusal() + "/" + fallback.unanswerable()
                + " p95=" + fallback.p95LatencyMs() + "ms"
                + " tokens=" + (fallback.promptTokens() + fallback.completionTokens())
                + " costMicros=" + fallback.costMicros()
                + " claimSupport=" + fallback.claimSupportRate()
                + " refCoverage=" + fallback.avgReferenceFactCoverage()
                + " forbidden=" + fallback.forbiddenViolations());
        System.out.println("[S6-AC06] totalSpentMicros=" + totalCostMicros
                + " (budget 5000000, safety stop 4500000)");
    }

    private static void writeCases(ObjectMapper mapper, Path file, List<CaseOutcome> cases) throws IOException {
        StringBuilder builder = new StringBuilder();
        for (CaseOutcome outcome : cases) {
            builder.append(mapper.writeValueAsString(outcome)).append('\n');
        }
        Files.writeString(file, builder.toString(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ 记录类型

    record CaseOutcome(String id, String spaceKey, boolean answerable, String status, String statusReason,
                       long latencyMs, long promptTokens, long completionTokens, long costMicros,
                       int citations, int supportedClaims, int claims, double referenceFactCoverage,
                       int forbiddenViolations, boolean refusalCorrect, String answer) {
    }

    record RunOutcome(String model, List<CaseOutcome> cases, long answerable, long answered,
                      long unanswerable, long correctRefusal, long totalClaims, long supportedClaims,
                      long citations, long promptTokens, long completionTokens, long costMicros,
                      double avgReferenceFactCoverage, int forbiddenViolations, long p95LatencyMs) {

        double answeredRate() {
            return answerable == 0 ? 0d : (double) answered / answerable;
        }

        double refusalRate() {
            return unanswerable == 0 ? 0d : (double) correctRefusal / unanswerable;
        }

        double claimSupportRate() {
            return totalClaims == 0 ? 0d : round((double) supportedClaims / totalClaims);
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("model", model);
            map.put("cases", cases.size());
            map.put("answerable", answerable);
            map.put("answered", answered);
            map.put("answeredRate", round(answeredRate()));
            map.put("unanswerable", unanswerable);
            map.put("correctRefusal", correctRefusal);
            map.put("refusalRate", round(refusalRate()));
            map.put("citations", citations);
            map.put("claims", totalClaims);
            map.put("supportedClaims", supportedClaims);
            map.put("claimSupportRate", claimSupportRate());
            map.put("avgReferenceFactCoverage", avgReferenceFactCoverage);
            map.put("forbiddenViolations", forbiddenViolations);
            map.put("promptTokens", promptTokens);
            map.put("completionTokens", completionTokens);
            map.put("totalTokens", promptTokens + completionTokens);
            map.put("costMicros", costMicros);
            map.put("costCny", costMicros / 1_000_000d);
            map.put("p95LatencyMs", p95LatencyMs);
            return map;
        }
    }
}
