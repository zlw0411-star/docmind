package com.example.docmind.service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

/**
 * 调用阿里云百炼 DashScope 的文本重排接口（gte-rerank-v2），对融合后的候选做精排。
 * 使用独立 HTTP/1.1 + 短超时客户端（默认 6 秒），无 key、超时或调用失败时快速降级为 RRF 融合顺序，不阻塞主链路。
 */
@Component
public class RerankClient {

    private static final Logger log = LoggerFactory.getLogger(RerankClient.class);
    private static final String DEFAULT_URL = "https://dashscope.aliyuncs.com/api/v1/services/rerank/text-rerank/text-rerank";
    private static final String DEFAULT_MODEL = "gte-rerank-v2";

    private final String apiKey;
    private final String url;
    private final String model;
    private final boolean enabled;
    private final RestClient rest;
    private final ObjectMapper mapper = new ObjectMapper();

    public RerankClient() {
        this("", DEFAULT_URL, DEFAULT_MODEL, false, 6);
    }

    @Autowired
    public RerankClient(
            @Value("${spring.ai.openai.api-key:}") String apiKey,
            @Value("${docmind.rerank.url:" + DEFAULT_URL + "}") String url,
            @Value("${docmind.rerank.model:" + DEFAULT_MODEL + "}") String model,
            @Value("${docmind.rerank.enabled:true}") boolean enabled,
            @Value("${docmind.rerank.timeout-seconds:6}") int timeoutSeconds) {
        this.apiKey = apiKey;
        this.url = url;
        this.model = model;
        this.enabled = enabled;
        int safeTimeout = Math.max(1, timeoutSeconds);
        HttpClient httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(Math.min(5, safeTimeout)))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofSeconds(safeTimeout));
        this.rest = RestClient.builder().requestFactory(factory).build();
    }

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
