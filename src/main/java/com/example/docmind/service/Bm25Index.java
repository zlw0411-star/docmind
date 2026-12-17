package com.example.docmind.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量倒排索引 BM25 引擎（中文按单字 + 二元组切分，英文数字按词），
 * 构建期预计算倒排表（term -> [(docId, tf)]）与文档长度数组，查询期仅遍历命中词项的倒排链。
 */
public class Bm25Index {

    private static final Pattern LATIN = Pattern.compile("[a-z0-9]+");
    private static final Pattern NON_CJK = Pattern.compile("[^\\u4e00-\\u9fa5]+");

    private record Posting(int docId, int tf) {}

    private final double k1 = 1.5;
    private final double b = 0.75;

    private final Map<String, List<Posting>> invertedIndex = new HashMap<>();
    private int[] docLengths = new int[0];
    private int docCount = 0;
    private double avgdl = 0;

    public static List<String> tokenize(String text) {
        List<String> tokens = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return tokens;
        }
        String lower = text.toLowerCase();
        Matcher m = LATIN.matcher(lower);
        while (m.find()) {
            tokens.add(m.group());
        }
        String cjk = NON_CJK.matcher(lower).replaceAll(" ");
        for (String seg : cjk.split("\\s+")) {
            if (seg.isEmpty()) {
                continue;
            }
            for (int i = 0; i < seg.length(); i++) {
                tokens.add(String.valueOf(seg.charAt(i)));
                if (i + 1 < seg.length()) {
                    tokens.add(seg.substring(i, i + 2));
                }
            }
        }
        return tokens;
    }

    public void build(List<String> texts) {
        invertedIndex.clear();
        docCount = texts == null ? 0 : texts.size();
        docLengths = new int[docCount];
        long totalLen = 0;
        for (int docId = 0; docId < docCount; docId++) {
            List<String> toks = tokenize(texts.get(docId));
            docLengths[docId] = toks.size();
            totalLen += toks.size();
            if (toks.isEmpty()) {
                continue;
            }
            Map<String, Integer> tfMap = new HashMap<>();
            for (String w : toks) {
                tfMap.merge(w, 1, Integer::sum);
            }
            for (Map.Entry<String, Integer> entry : tfMap.entrySet()) {
                invertedIndex.computeIfAbsent(entry.getKey(), k -> new ArrayList<>())
                        .add(new Posting(docId, entry.getValue()));
            }
        }
        avgdl = docCount == 0 ? 0 : (double) totalLen / docCount;
    }

    public double[] scoreAll(String query) {
        double[] scores = new double[docCount];
        if (docCount == 0) {
            return scores;
        }
        List<String> q = new ArrayList<>(new LinkedHashSet<>(tokenize(query)));
        double safeAvgdl = avgdl == 0 ? 1.0 : avgdl;
        for (String term : q) {
            List<Posting> postings = invertedIndex.get(term);
            if (postings == null || postings.isEmpty()) {
                continue;
            }
            int dfq = postings.size();
            double idf = Math.log(1 + (docCount - dfq + 0.5) / (dfq + 0.5));
            for (Posting p : postings) {
                int dl = docLengths[p.docId()];
                int f = p.tf();
                double norm = f + k1 * (1 - b + b * dl / safeAvgdl);
                scores[p.docId()] += idf * (f * (k1 + 1)) / norm;
            }
        }
        return scores;
    }

    public int vocabularySize() {
        return invertedIndex.size();
    }

    public int documentCount() {
        return docCount;
    }
}
