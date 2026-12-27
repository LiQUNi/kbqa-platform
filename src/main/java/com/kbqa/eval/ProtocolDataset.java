package com.kbqa.eval;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * S1 冻结协议的只读数据集：protocol / dev / holdout / qrels / evidence / corpus-manifest。
 *
 * <p>加载即校验：字段、引用完整性、qrels 与用例证据的一致性、语料 sha256。
 * 任何不一致都直接抛错——评测前发现数据漂移，比跑完之后无声地少算分母要好。
 */
public record ProtocolDataset(
        Path baseDir,
        ProtocolSpec spec,
        List<ProtocolCase> cases,
        Map<String, ProtocolEvidence> evidence,
        Map<String, Map<String, Integer>> qrels,
        Map<String, String> docPaths,
        Map<String, String> docHashes,
        Map<String, String> dataFileHashes
) {

    /** protocol.json 中本批评测需要的字段（metrics 说明文字不解析）。 */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProtocolSpec(String schemaVersion, String protocolVersion, String datasetVersion,
                               int k, Map<String, SpaceSpec> spaces) {

        @JsonIgnoreProperties(ignoreUnknown = true)
        public record SpaceSpec(String spaceName, List<String> seedDocKeys) {
        }
    }

    public static final String EXPECTED_PROTOCOL_VERSION = "s1-metrics-v1";

    public List<ProtocolCase> casesOf(String split) {
        return cases.stream().filter(testCase -> split.equals(testCase.split())).toList();
    }

    /** 该 query 的相关证据（grade≥2）→ grade；qrels 里没有该 query 时返回空表。 */
    public Map<String, Integer> relevantGrades(String queryId) {
        Map<String, Integer> grades = qrels.getOrDefault(queryId, Map.of());
        Map<String, Integer> relevant = new LinkedHashMap<>();
        grades.forEach((evidenceId, grade) -> {
            if (grade != null && grade >= 2) {
                relevant.put(evidenceId, grade);
            }
        });
        return relevant;
    }

    public static ProtocolDataset load(Path baseDir) throws IOException {
        Path evalDir = baseDir.resolve("eval");
        ObjectMapper mapper = new ObjectMapper();

        ProtocolSpec spec = mapper.readValue(evalDir.resolve("protocol.json").toFile(), ProtocolSpec.class);
        if (!EXPECTED_PROTOCOL_VERSION.equals(spec.protocolVersion())) {
            throw new IOException("协议版本不匹配：期望 " + EXPECTED_PROTOCOL_VERSION + "，实际 " + spec.protocolVersion());
        }
        if (spec.k() != RetrievalMetrics.DEFAULT_K) {
            throw new IOException("协议 K 与实现不一致：协议 " + spec.k() + "，实现 " + RetrievalMetrics.DEFAULT_K);
        }

        List<ProtocolCase> cases = new ArrayList<>();
        cases.addAll(readJsonl(mapper, evalDir.resolve("dev.jsonl"), ProtocolCase.class, "dev"));
        cases.addAll(readJsonl(mapper, evalDir.resolve("holdout.jsonl"), ProtocolCase.class, "holdout"));
        Set<String> caseIds = new LinkedHashSet<>();
        for (ProtocolCase testCase : cases) {
            if (!caseIds.add(testCase.id())) {
                throw new IOException("用例 ID 重复: " + testCase.id());
            }
        }

        List<ProtocolEvidence> evidenceList =
                readJsonl(mapper, evalDir.resolve("evidence.jsonl"), ProtocolEvidence.class, "evidence");
        Map<String, ProtocolEvidence> evidence = new LinkedHashMap<>();
        for (ProtocolEvidence item : evidenceList) {
            if (evidence.put(item.evidenceId(), item) != null) {
                throw new IOException("证据 ID 重复: " + item.evidenceId());
            }
        }

        Map<String, Map<String, Integer>> qrels = loadQrels(mapper, evalDir.resolve("qrels.jsonl"));

        Map<String, String> docPaths = new LinkedHashMap<>();
        Map<String, String> docHashes = new LinkedHashMap<>();
        loadManifest(mapper, baseDir.resolve("corpus-manifest.json"), docPaths, docHashes);

        Map<String, String> dataFileHashes = new LinkedHashMap<>();
        for (String name : List.of("eval/protocol.json", "eval/dev.jsonl", "eval/holdout.jsonl",
                "eval/qrels.jsonl", "eval/evidence.jsonl", "eval/split-manifest.json", "corpus-manifest.json")) {
            Path file = baseDir.resolve(name);
            dataFileHashes.put(name, sha256Hex(Files.readAllBytes(file)));
        }

        ProtocolDataset dataset = new ProtocolDataset(baseDir.toAbsolutePath(), spec, List.copyOf(cases),
                Map.copyOf(evidence), Map.copyOf(qrels), Map.copyOf(docPaths), Map.copyOf(docHashes),
                Map.copyOf(dataFileHashes));
        dataset.validateReferences();
        dataset.verifyCorpusHashes();
        return dataset;
    }

    private record QrelsEntry(String queryId, String evidenceId, int grade) {
    }

    private static Map<String, Map<String, Integer>> loadQrels(ObjectMapper mapper, Path file) throws IOException {
        Map<String, Map<String, Integer>> qrels = new LinkedHashMap<>();
        for (QrelsEntry entry : readJsonl(mapper, file, QrelsEntry.class, "qrels")) {
            Map<String, Integer> perQuery = qrels.computeIfAbsent(entry.queryId(), key -> new LinkedHashMap<>());
            if (perQuery.put(entry.evidenceId(), entry.grade()) != null) {
                throw new IOException("qrels 重复项: " + entry.queryId() + "/" + entry.evidenceId());
            }
        }
        return qrels;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record ManifestDoc(String docKey, String path, String sha256) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Manifest(List<ManifestDoc> documents) {
    }

    private static void loadManifest(ObjectMapper mapper, Path file,
                                     Map<String, String> docPaths, Map<String, String> docHashes) throws IOException {
        Manifest manifest = mapper.readValue(file.toFile(), Manifest.class);
        if (manifest.documents() == null || manifest.documents().isEmpty()) {
            throw new IOException("corpus-manifest 没有文档: " + file);
        }
        for (ManifestDoc doc : manifest.documents()) {
            docPaths.put(doc.docKey(), doc.path());
            docHashes.put(doc.docKey(), doc.sha256());
        }
    }

    private void validateReferences() throws IOException {
        for (ProtocolCase testCase : cases) {
            if (!spec.spaces().containsKey(testCase.spaceKey())) {
                throw new IOException("用例 " + testCase.id() + " 的 spaceKey 未在协议登记: " + testCase.spaceKey());
            }
            for (String docKey : testCase.docKeys()) {
                if (!docPaths.containsKey(docKey)) {
                    throw new IOException("用例 " + testCase.id() + " 引用了 corpus-manifest 之外的 docKey: " + docKey);
                }
            }
            for (String evidenceId : testCase.evidenceIds()) {
                ProtocolEvidence item = evidence.get(evidenceId);
                if (item == null) {
                    throw new IOException("用例 " + testCase.id() + " 引用了不存在的证据: " + evidenceId);
                }
                if (!testCase.docKeys().contains(item.docKey())) {
                    throw new IOException("用例 " + testCase.id() + " 的证据 " + evidenceId
                            + " 属于 " + item.docKey() + "，但 docKeys 未包含该文档");
                }
            }
            Set<String> relevant = relevantGrades(testCase.id()).keySet();
            if (testCase.answerable() && relevant.isEmpty()) {
                throw new IOException("可答用例 " + testCase.id() + " 缺少 grade≥2 的 qrels，Recall 分母为 0");
            }
            if (!testCase.answerable() && !relevant.isEmpty()) {
                throw new IOException("不可答用例 " + testCase.id() + " 却登记了 grade≥2 的 qrels");
            }
            if (testCase.answerable() && !relevant.equals(new LinkedHashSet<>(testCase.evidenceIds()))) {
                throw new IOException("用例 " + testCase.id() + " 的 evidenceIds 与 qrels 不一致: "
                        + testCase.evidenceIds() + " vs " + relevant);
            }
        }
        for (Map.Entry<String, Map<String, Integer>> entry : qrels.entrySet()) {
            if (!cases.stream().anyMatch(testCase -> testCase.id().equals(entry.getKey()))) {
                throw new IOException("qrels 引用了不存在的 queryId: " + entry.getKey());
            }
            for (String evidenceId : entry.getValue().keySet()) {
                if (!evidence.containsKey(evidenceId)) {
                    throw new IOException("qrels 引用了不存在的证据: " + evidenceId);
                }
            }
        }
        for (ProtocolDataset.ProtocolSpec.SpaceSpec space : spec.spaces().values()) {
            for (String docKey : space.seedDocKeys()) {
                if (!docPaths.containsKey(docKey)) {
                    throw new IOException("空间 " + space.spaceName() + " 播种了 corpus-manifest 之外的 docKey: " + docKey);
                }
            }
        }
    }

    /** 语料是冻结输入：文件内容必须与 manifest 记录的 sha256 一致，否则立即失败。 */
    private void verifyCorpusHashes() throws IOException {
        for (Map.Entry<String, String> entry : docPaths.entrySet()) {
            Path file = Path.of(entry.getValue());
            if (!Files.isRegularFile(file)) {
                throw new IOException("语料文件不存在: " + file.toAbsolutePath());
            }
            String actual = sha256Hex(Files.readAllBytes(file));
            String expected = docHashes.get(entry.getKey());
            if (!actual.equalsIgnoreCase(expected)) {
                throw new IOException("语料 hash 与 manifest 不一致: " + entry.getKey()
                        + "（manifest " + expected + "，实际 " + actual + "）");
            }
        }
    }

    private static <T> List<T> readJsonl(ObjectMapper mapper, Path file, Class<T> type, String label)
            throws IOException {
        if (!Files.isRegularFile(file)) {
            throw new IOException(label + " 文件不存在: " + file.toAbsolutePath());
        }
        List<T> items = new ArrayList<>();
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i).trim();
            if (line.isEmpty()) {
                continue;
            }
            try {
                items.add(mapper.readValue(line, type));
            } catch (Exception e) {
                throw new IOException(label + " 第 " + (i + 1) + " 行无法解析: " + e.getMessage(), e);
            }
        }
        return items;
    }

    static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }
}
