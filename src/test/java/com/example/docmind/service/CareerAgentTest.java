package com.example.docmind.service;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import com.example.docmind.model.ResumeRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.Mockito;
import org.springframework.ai.vectorstore.VectorStore;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CareerAgentTest {

    @Test
    void resumeStoreShouldSaveOverwriteReloadAndDelete(@TempDir Path tempDir) {
        ResumeStore store = new ResumeStore(tempDir);
        ResumeRecord r1 = store.saveResume("张三-Java简历.pdf", "熟悉 Java、Spring Boot、Redis", 2);
        ResumeRecord r1Updated = store.saveResume("张三-Java简历.pdf", "熟悉 Java、Spring Boot、Spring AI、Redis、pgvector", 3);

        assertEquals(r1.id(), r1Updated.id());
        assertEquals(1, store.listResumes().size());

        store.saveTargetJd("Java AI 应用开发", "要求掌握 Spring Boot、Spring AI、RAG、Redis、Kafka");

        ResumeStore reloaded = new ResumeStore(tempDir);
        reloaded.load();
        assertEquals(1, reloaded.listResumes().size());
        assertTrue(reloaded.getResume(r1.id()).orElseThrow().content().contains("pgvector"));
        assertEquals("Java AI 应用开发", reloaded.getTargetJd().orElseThrow().title());

        assertTrue(reloaded.deleteResume(r1.id()));
        assertTrue(reloaded.listResumes().isEmpty());
    }

    @Test
    void jdMatchServiceShouldRespectWordBoundariesAndCalculateScore() {
        JdMatchService matcher = new JdMatchService();
        String resume = "熟练使用 JavaScript、Google Cloud、Spring Boot、Redis、RAG 与 Agent 开发。";
        String jd = "岗位要求：熟悉 Java、Spring Boot、Redis、Kafka、RAG、Go。";

        JdMatchService.MatchReport report = matcher.analyze(resume, jd);
        // 命中 Spring Boot, Redis, RAG (3/6 = 50%)；Java 不应误匹配 JavaScript，Go 不应误匹配 Google
        assertTrue(report.matchedKeywords().containsAll(List.of("Spring Boot", "Redis", "RAG")));
        assertTrue(report.missingKeywords().containsAll(List.of("Java", "Kafka", "Go")));
        assertEquals(50, report.matchScore());
    }

    @Test
    void jdMatchServiceShouldNormalizeCommonSkillSynonyms() {
        JdMatchService matcher = new JdMatchService();
        String resume = "熟悉 K8s 容器编排、Golang 微服务、ES 全文检索与 PG 数据库。";
        String jd = "要求掌握 Kubernetes、Go、Elasticsearch、PostgreSQL。";

        JdMatchService.MatchReport report = matcher.analyze(resume, jd);
        assertEquals(100, report.matchScore());
        assertTrue(report.missingKeywords().isEmpty());
    }

    @Test
    void mockInterviewServiceShouldTrackRoundsAndAutoFinish() {
        MockInterviewService service = new MockInterviewService();
        service.startSession("c1", "Java 后端工程师", "r1", 2);

        service.recordTurn("c1", "项目深挖", "介绍一下你的RAG检索优化", "讲了BM25+向量+RRF", 8, "原理清晰，缺少压测数据");
        assertTrue(service.getSession("c1").orElseThrow().isActive());

        service.recordTurn("c1", "系统设计", "如何防止Agent工具调用死循环", "加最大步数和超时熔断", 9, "考虑全面");
        assertFalse(service.getSession("c1").orElseThrow().isActive());
        assertEquals(8.5, service.getSession("c1").orElseThrow().averageScore());
    }

    @Test
    void careerAgentToolsShouldEmitStartAndEndEvents(@TempDir Path tempDir) {
        ResumeStore resumeStore = new ResumeStore(tempDir);
        ResumeRecord r = resumeStore.saveResume("demo.md", "掌握 Java、Spring Boot、Spring AI、RAG、MySQL", 1);
        resumeStore.saveTargetJd("AI 后端工程师", "要求掌握 Java、Spring AI、RAG、Docker");

        DocumentStore docStore = new DocumentStore(tempDir.resolve("docs.json"));
        RetrievalService retrievalService = new RetrievalService(Mockito.mock(VectorStore.class), docStore, new RerankClient());
        MockInterviewService interviewService = new MockInterviewService();
        JdMatchService jdMatchService = new JdMatchService();

        List<String> events = new ArrayList<>();
        CareerAgentTools tools = new CareerAgentTools(
                "conv-test",
                r.id(),
                resumeStore,
                jdMatchService,
                retrievalService,
                interviewService,
                (type, toolName, args, result, durationMs) -> events.add(type + ":" + toolName)
        );

        String matchText = tools.analyzeJdMatch("");
        assertTrue(matchText.contains("75%"));
        assertTrue(matchText.contains("Docker"));
        assertEquals(List.of("tool_start:analyzeJdMatch", "tool_end:analyzeJdMatch"), events);
    }

    @Test
    void resumeStoreAndDocumentStoreShouldIsolateSessionsAndRemoveDeletedChunks(@TempDir Path tempDir) {
        ResumeStore store = new ResumeStore(tempDir);
        ResumeRecord aliceResume = store.saveResume("sess-alice01", "alice.md", "Alice 掌握 Rust 与 Kubernetes", 1);
        store.saveTargetJd("sess-alice01", "Rust 工程师", "要求 Rust 和 Kubernetes");
        store.saveResume("sess-bob0001", "bob.md", "Bob 掌握 Java 与 Spring AI", 1);

        assertEquals(1, store.listResumes("sess-alice01").size());
        assertEquals("alice.md", store.listResumes("sess-alice01").get(0).filename());
        assertTrue(store.getResume("sess-bob0001", aliceResume.id()).isEmpty());
        assertTrue(store.getTargetJd("sess-bob0001").isEmpty());

        DocumentStore docStore = new DocumentStore(tempDir.resolve("docs.json"));
        docStore.addAll(List.of(
                new org.springframework.ai.document.Document("id-alice-1", "Alice Rust Kubernetes",
                        java.util.Map.of("source", "alice.md", "owner", "sess-alice01")),
                new org.springframework.ai.document.Document("id-bob-1", "Bob Java Spring AI",
                        java.util.Map.of("source", "bob.md", "owner", "sess-bob0001"))
        ));

        assertEquals(1, docStore.search("Rust", 5, "sess-alice01").size());
        assertTrue(docStore.search("Rust", 5, "sess-bob0001").isEmpty());

        List<String> removedIds = docStore.removeBySource("sess-alice01", "alice.md");
        assertEquals(List.of("id-alice-1"), removedIds);
        assertTrue(docStore.search("Rust", 5, "sess-alice01").isEmpty());
        assertEquals(1, docStore.size());
    }
}
