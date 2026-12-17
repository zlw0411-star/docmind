package com.example.docmind.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 混合检索 + 精排：
 *   1) 向量检索 Top-N（语义）
 *   2) BM25 关键词检索 Top-N（字面）
 *   3) RRF 融合两路结果
 *   4) DashScope Rerank 精排取 Top-K
 */
@Service
public class RetrievalService {

    private static final Logger log = LoggerFactory.getLogger(RetrievalService.class);

    private final VectorStore vectorStore;
    private final DocumentStore documentStore;
    private final RerankClient rerankClient;

    @Value("${docmind.retrieval.vector-top-k:20}")
    private int vectorTopK = 20;

    @Value("${docmind.retrieval.bm25-top-k:20}")
    private int bm25TopK = 20;

    @Value("${docmind.retrieval.fusion-top-k:8}")
    private int fusionTopK = 8;

    @Value("${docmind.retrieval.rerank-top-k:4}")
    private int rerankTopK = 4;

    public RetrievalService(VectorStore vectorStore, DocumentStore documentStore, RerankClient rerankClient) {
        this.vectorStore = vectorStore;
        this.documentStore = documentStore;
        this.rerankClient = rerankClient;
    }

    public List<Document> retrieve(String query) {
        return retrieve(query, null);
    }

    public List<Document> retrieve(String query, String ownerId) {
        List<Document> vectorHits;
        try {
            SearchRequest.Builder reqBuilder = SearchRequest.builder()
                    .query(query)
                    .topK(vectorTopK);
            if (ownerId != null && !ownerId.isBlank()) {
                String safeOwner = ResumeStore.normalizeOwner(ownerId);
                reqBuilder.filterExpression("owner == '" + safeOwner + "'");
            }
            List<Document> found = vectorStore.similaritySearch(reqBuilder.build());
            if (found == null) {
                vectorHits = List.of();
            } else if (ownerId == null || ownerId.isBlank()) {
                vectorHits = found;
            } else {
                vectorHits = found.stream()
                        .filter(d -> DocumentStore.matchesOwner(d, ownerId))
                        .toList();
            }
        } catch (Exception e) {
            log.warn("向量检索失败，降级为仅 BM25 检索: {}", e.toString());
            vectorHits = List.of();
        }
        List<Document> bm25Hits = documentStore.search(query, bm25TopK, ownerId);

        List<Document> fused = rrfFuse(vectorHits, bm25Hits, fusionTopK);

        List<String> texts = fused.stream().map(Document::getText).toList();
        List<Integer> order = rerankClient.rerank(query, texts, rerankTopK);

        List<Document> result = new ArrayList<>();
        Set<Integer> used = new HashSet<>();
        for (int idx : order) {
            if (idx >= 0 && idx < fused.size() && used.add(idx)) {
                result.add(fused.get(idx));
            }
            if (result.size() >= rerankTopK) {
                break;
            }
        }
        return result;
    }

    /** Reciprocal Rank Fusion，按文本去重合并两路排名。 */
    private List<Document> rrfFuse(List<Document> a, List<Document> b, int k) {
        final int K = 60;
        Map<String, Document> byText = new LinkedHashMap<>();
        Map<String, Double> score = new HashMap<>();
        for (int i = 0; i < a.size(); i++) {
            String t = a.get(i).getText();
            byText.putIfAbsent(t, a.get(i));
            score.merge(t, 1.0 / (K + i + 1), Double::sum);
        }
        for (int i = 0; i < b.size(); i++) {
            String t = b.get(i).getText();
            byText.putIfAbsent(t, b.get(i));
            score.merge(t, 1.0 / (K + i + 1), Double::sum);
        }
        return score.entrySet().stream()
                .sorted((x, y) -> Double.compare(y.getValue(), x.getValue()))
                .limit(k)
                .map(e -> byText.get(e.getKey()))
                .toList();
    }
}
