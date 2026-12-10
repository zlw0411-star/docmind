package com.example.docmind.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 调用阿里云百炼 DashScope 的文本重排接口（gte-rerank-v2），对融合后的候选做精排。
 * 无 key 或调用失败时自动降级为原始顺序，不影响主流程。
 */
@Component
public class RerankClient {

    private static final Logger log = LoggerFactory.getLogger(RerankClient.class);

    @Value("${spring.ai.openai.api-key:}")
    private String apiKey;

    @Value("${docmind.rerank.url:https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank}")
    private String url;

    @Value("${docmind.rerank.model:gte-rerank-v2}")
    private String model;

    @Value("${docmind.rerank.enabled:true}")
    private boolean enabled;

    private final RestClient rest = RestClient.create();
    private final ObjectMapper mapper = new ObjectMapper();

    /**
     * @return 按相关度从高到低排列的下标列表（对应入参 docs）
     */
    public List<Integer> rerank(String query, List<String> docs, int topN) {
        List<Integer> identity = identity(docs.size(), topN);
        if (docs.isEmpty()) {
            return identity;
        }
        if (!enabled || apiKey == null || apiKey.isBlank()) {
            return identity;
        }
        try {
            Map<String, Object> body = new HashMap<>();
            body.put("model", model);
            body.put("input", Map.of("query", query, "documents", docs));
            body.put("parameters", Map.of("return_documents", false, "top_n", Math.min(topN, docs.size())));

            String resp = rest.post()
                    .uri(url)
                    .header("Authorization", "Bearer " + apiKey)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            JsonNode results = mapper.readTree(resp).path("output").path("results");
            List<Integer> order = new ArrayList<>();
            if (results.isArray()) {
                for (JsonNode r : results) {
                    order.add(r.path("index").asInt());
                }
            }
            return order.isEmpty() ? identity : order;
        } catch (Exception e) {
            log.warn("Rerank 调用失败，降级为融合顺序: {}", e.toString());
            return identity;
        }
    }

    private List<Integer> identity(int n, int topN) {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < n && i < topN; i++) {
            l.add(i);
        }
        return l;
    }
}
