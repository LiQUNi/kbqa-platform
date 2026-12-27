package com.kbqa.kb.retrieval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * BM25（Okapi）打分，参数冻结：k1=1.2、b=0.75。
 *
 * <p>分词（D-04 冻结）：CJK 连续串切 bigram（单字串保留单字）；字母数字串小写后整体成项；
 * 标点丢弃。查询与文档用同一分词器，因此分数只表示“词面相关”，不是答案概率。
 *
 * <p>排序：分数降序；同分按文档 ID 字典序，保证重跑与跨环境可复现。零分不返回。
 */
public final class Bm25Scorer {

    public static final double K1 = 1.2;
    public static final double B = 0.75;

    private Bm25Scorer() {
    }

    public record Doc(String id, String text) {
    }

    public record Scored(String id, double score) {
    }

    public static List<Scored> rank(String query, List<Doc> docs) {
        if (query == null || query.isBlank() || docs == null || docs.isEmpty()) {
            return List.of();
        }
        List<String> queryTerms = new ArrayList<>(new HashSet<>(tokenize(query)));
        if (queryTerms.isEmpty()) {
            return List.of();
        }
        int n = docs.size();
        Map<String, List<String>> docTerms = new LinkedHashMap<>();
        double totalLength = 0;
        for (Doc doc : docs) {
            List<String> terms = tokenize(doc.text());
            docTerms.put(doc.id(), terms);
            totalLength += terms.size();
        }
        double averageLength = totalLength / n;
        Map<String, Integer> documentFrequency = new HashMap<>();
        for (List<String> terms : docTerms.values()) {
            Set<String> distinct = new HashSet<>(terms);
            for (String term : distinct) {
                documentFrequency.merge(term, 1, Integer::sum);
            }
        }

        List<Scored> scored = new ArrayList<>();
        for (Doc doc : docs) {
            List<String> terms = docTerms.get(doc.id());
            if (terms.isEmpty()) continue;
            Map<String, Integer> frequencies = new HashMap<>();
            for (String term : terms) frequencies.merge(term, 1, Integer::sum);
            double score = 0;
            for (String term : queryTerms) {
                Integer tf = frequencies.get(term);
                if (tf == null) continue;
                int df = documentFrequency.getOrDefault(term, 0);
                double idf = Math.log(1 + (n - df + 0.5) / (df + 0.5));
                double denominator = tf + K1 * (1 - B + B * terms.size() / averageLength);
                score += idf * (tf * (K1 + 1)) / denominator;
            }
            if (score > 0) {
                scored.add(new Scored(doc.id(), score));
            }
        }
        scored.sort((a, b) -> {
            int byScore = Double.compare(b.score(), a.score());
            return byScore != 0 ? byScore : a.id().compareTo(b.id());
        });
        return scored;
    }

    /** 文本 → 词项列表（保留重复，用于 tf）。 */
    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return tokens;
        }
        StringBuilder cjk = new StringBuilder();
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (isCjk(c)) {
                flushWord(word, tokens);
                cjk.append(c);
            } else if (Character.isLetterOrDigit(c)) {
                flushCjk(cjk, tokens);
                word.append(Character.toLowerCase(c));
            } else {
                flushCjk(cjk, tokens);
                flushWord(word, tokens);
            }
        }
        flushCjk(cjk, tokens);
        flushWord(word, tokens);
        return tokens;
    }

    private static void flushCjk(StringBuilder cjk, List<String> tokens) {
        if (cjk.isEmpty()) return;
        if (cjk.length() == 1) {
            tokens.add(cjk.toString());
        } else {
            for (int i = 0; i + 1 < cjk.length(); i++) {
                tokens.add(cjk.substring(i, i + 2));
            }
        }
        cjk.setLength(0);
    }

    private static void flushWord(StringBuilder word, List<String> tokens) {
        if (word.isEmpty()) return;
        tokens.add(word.toString());
        word.setLength(0);
    }

    private static boolean isCjk(char c) {
        return (c >= '\u4E00' && c <= '\u9FFF') || (c >= '\u3400' && c <= '\u4DBF');
    }
}
