package com.example.docmind.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量 BM25 索引（中文按单字 + 二元组切分，英文数字按词），用于关键词召回。
 */
public class Bm25Index {

    private static final Pattern LATIN = Pattern.compile("[a-z0-9]+");
    private static final Pattern NON_CJK = Pattern.compile("[^\\u4e00-\\u9fa5]+");

    private final double k1 = 1.5;
    private final double b = 0.75;

    private final List<List<String>> docs = new ArrayList<>();
    private final Map<String, Integer> df = new HashMap<>();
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
        docs.clear();
        df.clear();
        int total = 0;
        for (String t : texts) {
            List<String> toks = tokenize(t);
            docs.add(toks);
            total += toks.size();
            for (String w : new HashSet<>(toks)) {
                df.merge(w, 1, Integer::sum);
            }
        }
        avgdl = docs.isEmpty() ? 0 : (double) total / docs.size();
    }

    public double[] scoreAll(String query) {
        double[] scores = new double[docs.size()];
        int n = docs.size();
        if (n == 0) {
            return scores;
        }
        List<String> q = new ArrayList<>(new LinkedHashSet<>(tokenize(query)));
        for (int i = 0; i < n; i++) {
            List<String> d = docs.get(i);
            int dl = d.size();
            Map<String, Integer> tf = new HashMap<>();
            for (String w : d) {
                tf.merge(w, 1, Integer::sum);
            }
            double s = 0;
            for (String term : q) {
                Integer f = tf.get(term);
                if (f == null) {
                    continue;
                }
                int dfq = df.getOrDefault(term, 0);
                double idf = Math.log(1 + (n - dfq + 0.5) / (dfq + 0.5));
                double norm = f + k1 * (1 - b + b * dl / (avgdl == 0 ? 1 : avgdl));
                s += idf * (f * (k1 + 1)) / norm;
            }
            scores[i] = s;
        }
        return scores;
    }
}
