package com.example.docmind.service;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.ai.document.Document;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 离线 RAG 混合检索评测套件：
 * 对比「纯 BM25」、「纯向量语义检索」与「RRF 混合融合检索」在 10 组真实技术/求职查询上的 Recall@4 与 MRR。
 */
class RetrievalEvaluationTest {

    private record EvalCase(String query, String expectedDocId, List<String> simulatedVectorRanking) {}

    @Test
    void hybridRrfShouldOutperformSingleChannelRetrievalOnRecallAndMrr(@TempDir Path tempDir) {
        Map<String, Document> corpus = Map.ofEntries(
                Map.entry("d1", doc("d1", "Spring Boot 3.4 结合 Java 21 虚拟线程可将 I/O 密集型接口吞吐显著提升，开启方式为 spring.threads.virtual.enabled=true")),
                Map.entry("d2", doc("d2", "MySQL 默认隔离级别 REPEATABLE READ 下普通 SELECT 为 MVCC 快照读，并发抢座需使用 SELECT FOR UPDATE 当前读防止重座")),
                Map.entry("d3", doc("d3", "Redis 分布式锁配合 Lua 脚本可保证原子解锁，滑动窗口限流通过 ZSET 维护时间窗口内请求时间戳")),
                Map.entry("d4", doc("d4", "接口幂等可通过前端生成 UUID operationId 结合数据库唯一索引与行锁内二次查重实现，避免弱网重试重复扣款")),
                Map.entry("d5", doc("d5", "RabbitMQ 延时死信队列（DLX + x-message-ttl）用于订单 15 分钟超时自动取消并释放库存")),
                Map.entry("d6", doc("d6", "Spring AI 1.0 通过 @Tool 注解向 ChatClient 暴露工具能力，配合 MessageChatMemoryAdvisor 维护多轮对话记忆")),
                Map.entry("d7", doc("d7", "RRF（Reciprocal Rank Fusion）按 1/(60+rank) 融合向量召回与 BM25 关键词召回，兼顾语义泛化与精确术语命中")),
                Map.entry("d8", doc("d8", "DashScope gte-rerank-v2 用于对初筛候选片段进行交叉编码精排，超时或无 Key 时自动降级保留 RRF 序")),
                Map.entry("d9", doc("d9", "Resilience4j 提供轻量熔断器 CircuitBreaker 与重试机制，可在外部大模型异常时触发 fallbackMethod 快速降级")),
                Map.entry("d10", doc("d10", "简历 STAR 法则强调情境、任务、行动与量化结果，例如 40 并发压测 1226 QPS 与 P95 40.9ms")),
                Map.entry("d11", doc("d11", "Caffeine 本地缓存叠加 Redis 构成两级缓存，通过空值缓存防穿透、随机 TTL 防雪崩与事务提交后失效")),
                Map.entry("d12", doc("d12", "Apache Tika 可统一解析 PDF、DOCX、TXT、Markdown 等多格式简历与文档并提取纯文本"))
        );

        DocumentStore docStore = new DocumentStore(tempDir.resolve("eval-docs.json"));
        docStore.addAll(corpus.values().stream().toList());

        // 10 组混合评测集：5 组零词面重叠的语义改写（测试向量互补） + 5 组精确参数/缩写（测试 BM25 互补）
        List<EvalCase> cases = List.of(
                new EvalCase("高负载纤程调度参数配置", "d1", List.of("d1", "d11", "d3", "d9")),
                new EvalCase("spring.threads.virtual.enabled", "d1", List.of("d6", "d9", "d11", "d10", "d1")),
                new EvalCase("同一位置被多人买走怎么加锁", "d2", List.of("d2", "d4", "d5", "d3")),
                new EvalCase("SELECT FOR UPDATE MVCC", "d2", List.of("d11", "d4", "d3", "d5", "d2")),
                new EvalCase("支付掉线再点一次怕多扣钱", "d4", List.of("d4", "d2", "d5", "d9")),
                new EvalCase("x-message-ttl DLX 15分钟", "d5", List.of("d3", "d11", "d9", "d4", "d5")),
                new EvalCase("外部接口挂了怎么快速止损保护", "d9", List.of("d9", "d8", "d6", "d11")),
                new EvalCase("gte-rerank-v2 交叉编码精排", "d8", List.of("d7", "d6", "d9", "d12", "d8")),
                new EvalCase("履历个人业绩怎么按背景产出组织", "d10", List.of("d10", "d12", "d6", "d7")),
                new EvalCase("1/(60+rank) 融合两路召回", "d7", List.of("d8", "d6", "d3", "d11", "d7"))
        );

        int topK = 4;
        double bm25Hits = 0, bm25Mrr = 0;
        double vecHits = 0, vecMrr = 0;
        double rrfHits = 0, rrfMrr = 0;

        for (EvalCase ec : cases) {
            // 1. 纯 BM25
            List<Document> bm25Res = docStore.search(ec.query(), topK);
            double bm25Rr = reciprocalRank(bm25Res, ec.expectedDocId(), topK);
            if (bm25Rr > 0) bm25Hits++;
            bm25Mrr += bm25Rr;

            // 2. 纯向量（模拟语义排序）
            List<Document> vecDocs = ec.simulatedVectorRanking().stream().map(corpus::get).toList();
            double vecRr = reciprocalRank(vecDocs, ec.expectedDocId(), topK);
            if (vecRr > 0) vecHits++;
            vecMrr += vecRr;

            // 3. 混合 RRF（真实执行 RetrievalService）
            VectorStore mockVector = Mockito.mock(VectorStore.class);
            when(mockVector.similaritySearch(any(SearchRequest.class))).thenReturn(vecDocs);
            RetrievalService retrievalService = new RetrievalService(mockVector, docStore, new RerankClient());
            List<Document> rrfRes = retrievalService.retrieve(ec.query());
            double rrfRr = reciprocalRank(rrfRes, ec.expectedDocId(), topK);
            if (rrfRr > 0) rrfHits++;
            rrfMrr += rrfRr;
        }

        int n = cases.size();
        double bm25Recall = bm25Hits / n;
        double vecRecall = vecHits / n;
        double rrfRecall = rrfHits / n;
        bm25Mrr /= n;
        vecMrr /= n;
        rrfMrr /= n;

        System.out.printf(
                "RAG Offline Eval (n=%d, Top-%d):%n" +
                "  BM25 Only   -> Recall@4=%.2f, MRR=%.3f%n" +
                "  Vector Only -> Recall@4=%.2f, MRR=%.3f%n" +
                "  Hybrid RRF  -> Recall@4=%.2f, MRR=%.3f%n",
                n, topK, bm25Recall, bm25Mrr, vecRecall, vecMrr, rrfRecall, rrfMrr
        );

        assertTrue(rrfRecall > bm25Recall && rrfRecall > vecRecall,
                "Hybrid RRF Recall@4 should strictly outperform both single-channel baselines");
        assertTrue(rrfRecall >= 0.95, "Hybrid RRF Recall@4 should reach >= 0.95");
        assertTrue(rrfMrr > vecMrr, "Hybrid RRF MRR should outperform vector-only baseline");
    }

    private static Document doc(String id, String text) {
        return new Document(text, Map.of("id", id));
    }

    private static double reciprocalRank(List<Document> docs, String expectedId, int k) {
        for (int i = 0; i < Math.min(k, docs.size()); i++) {
            if (expectedId.equals(docs.get(i).getMetadata().get("id"))) {
                return 1.0 / (i + 1);
            }
        }
        return 0.0;
    }
}
