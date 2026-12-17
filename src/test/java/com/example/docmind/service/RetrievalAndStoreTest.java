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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

class RetrievalAndStoreTest {

    @Test
    void bm25ShouldRankRelevantChineseAndEnglishDocsHigher() {
        Bm25Index index = new Bm25Index();
        index.build(List.of(
                "员工报销流程需要在每月25日前提交发票",
                "合同违约金为合同总金额的20%，逾期按日千分之五计息",
                "Spring AI supports OpenAI and DashScope models"
        ));

        double[] scores = index.scoreAll("合同违约金是多少");
        assertTrue(scores[1] > scores[0]);
        assertTrue(scores[1] > scores[2]);

        double[] enScores = index.scoreAll("DashScope");
        assertTrue(enScores[2] > 0);
        assertEquals(0.0, enScores[0]);
        assertEquals(3, index.documentCount());
        assertTrue(index.vocabularySize() > 10);
    }

    @Test
    void rerankClientShouldFailFastToIdentityOrderOnUnreachableEndpoint() {
        RerankClient client = new RerankClient(
                "sk-test-key",
                "http://127.0.0.1:1/unreachable-rerank",
                "gte-rerank-v2",
                true,
                1
        );
        List<Integer> order = client.rerank("Redis 缓存", List.of("文档A", "文档B", "文档C"), 2);
        assertEquals(List.of(0, 1), order);
    }

    @Test
    void documentStoreShouldPersistAndReload(@TempDir Path tempDir) {
        Path file = tempDir.resolve("docs.json");
        DocumentStore store = new DocumentStore(file);
        store.addAll(List.of(
                new Document("合同违约金为20%", Map.of("source", "contract.pdf")),
                new Document("年假每年10天", Map.of("source", "hr.docx"))
        ));

        List<Document> hits = store.search("违约金", 5);
        assertFalse(hits.isEmpty());
        assertEquals("contract.pdf", hits.get(0).getMetadata().get("source"));

        DocumentStore reloaded = new DocumentStore(file);
        reloaded.load();
        assertEquals(2, reloaded.size());
        assertEquals("hr.docx", reloaded.search("年假", 1).get(0).getMetadata().get("source"));
    }

    @Test
    void retrievalServiceShouldFallbackToBm25WhenVectorStoreFails(@TempDir Path tempDir) {
        DocumentStore store = new DocumentStore(tempDir.resolve("docs.json"));
        store.addAll(List.of(
                new Document("报销标准：一线城市住宿每天不超过600元", Map.of("source", "finance.md")),
                new Document("办公室门禁卡遗失需到行政前台补办", Map.of("source", "admin.md"))
        ));

        VectorStore failingVectorStore = Mockito.mock(VectorStore.class);
        when(failingVectorStore.similaritySearch(any(SearchRequest.class)))
                .thenThrow(new RuntimeException("API key missing"));

        RerankClient rerankClient = new RerankClient(); // no API key -> degrades to identity order
        RetrievalService retrievalService = new RetrievalService(failingVectorStore, store, rerankClient);

        List<Document> results = retrievalService.retrieve("一线城市住宿报销标准");
        assertFalse(results.isEmpty());
        assertTrue(results.get(0).getText().contains("600元"));
    }

    @Test
    void retrievalServiceShouldPushDownOwnerFilterExpressionToVectorStore(@TempDir Path tempDir) {
        DocumentStore store = new DocumentStore(tempDir.resolve("docs.json"));
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        org.mockito.ArgumentCaptor<SearchRequest> captor = org.mockito.ArgumentCaptor.forClass(SearchRequest.class);
        when(vectorStore.similaritySearch(captor.capture())).thenReturn(List.of(
                new Document("id-1", "Alice Redis 经验", Map.of("source", "alice.md", "owner", "sess-alice01"))
        ));

        RetrievalService retrievalService = new RetrievalService(vectorStore, store, new RerankClient());
        List<Document> results = retrievalService.retrieve("Redis", "sess-alice01");
        assertEquals(1, results.size());
        assertTrue(captor.getValue().hasFilterExpression());
        assertTrue(captor.getValue().getFilterExpression().toString().contains("sess-alice01"));
    }
}
