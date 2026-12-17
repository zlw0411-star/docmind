package com.example.docmind.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.example.docmind.model.ResumeRecord;
import com.example.docmind.model.TargetJd;
import com.example.docmind.service.IngestService;
import com.example.docmind.service.JdMatchService;
import com.example.docmind.service.MockInterviewService;
import com.example.docmind.service.ResumeStore;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * 简历管理、目标岗位 JD 管理与即时关键词匹配接口（支持 X-DocMind-Session 会话隔离）。
 */
@RestController
@RequestMapping("/api")
public class CareerController {

    public static final String SESSION_HEADER = "X-DocMind-Session";

    private final IngestService ingestService;
    private final ResumeStore resumeStore;
    private final JdMatchService jdMatchService;
    private final MockInterviewService mockInterviewService;

    public CareerController(IngestService ingestService,
                            ResumeStore resumeStore,
                            JdMatchService jdMatchService,
                            MockInterviewService mockInterviewService) {
        this.ingestService = ingestService;
        this.resumeStore = resumeStore;
        this.jdMatchService = jdMatchService;
        this.mockInterviewService = mockInterviewService;
    }

    @PostMapping(value = "/resumes/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Map<String, Object> uploadResume(
            @RequestParam("file") MultipartFile file,
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) throws Exception {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
        }
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        String filename = file.getOriginalFilename() != null ? file.getOriginalFilename() : "resume.txt";
        Resource resource = new ByteArrayResource(file.getBytes()) {
            @Override
            public String getFilename() {
                return filename;
            }
        };
        IngestService.IngestResult result = ingestService.ingestWithText(resource, ownerId);
        if (result.fullText().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "未能从文件中提取到文本内容，请确认文件不是纯图片扫描件");
        }
        ResumeRecord record = resumeStore.saveResume(ownerId, filename, result.fullText(), result.chunks());
        return toSummary(record);
    }

    @GetMapping("/resumes")
    public List<Map<String, Object>> listResumes(
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        return resumeStore.listResumes(ownerId).stream().map(this::toSummary).toList();
    }

    @DeleteMapping("/resumes/{id}")
    public Map<String, Object> deleteResume(
            @PathVariable String id,
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        Optional<ResumeRecord> removed = resumeStore.removeResume(ownerId, id);
        removed.ifPresent(r -> ingestService.deleteBySource(ownerId, r.filename()));
        return Map.of("deleted", removed.isPresent(), "id", id);
    }

    @GetMapping("/jd")
    public Map<String, Object> getTargetJd(
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        return resumeStore.getTargetJd(ownerId)
                .map(jd -> Map.<String, Object>of(
                        "exists", true,
                        "title", jd.title(),
                        "content", jd.content(),
                        "updatedAt", jd.updatedAt()
                ))
                .orElseGet(() -> Map.of("exists", false, "title", "", "content", "", "updatedAt", ""));
    }

    public record SaveJdRequest(String title, String content) {}

    @PostMapping("/jd")
    public TargetJd saveTargetJd(
            @RequestBody SaveJdRequest req,
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        if (req.content() == null || req.content().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "岗位 JD 内容不能为空");
        }
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        return resumeStore.saveTargetJd(ownerId, req.title(), req.content());
    }

    @GetMapping("/jd/match")
    public Map<String, Object> matchResumeWithJd(
            @RequestParam(value = "resumeId", required = false) String resumeId,
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        ResumeRecord resume = resumeStore.getResume(ownerId, resumeId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先上传简历"));
        TargetJd jd = resumeStore.getTargetJd(ownerId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "请先保存目标岗位 JD"));

        JdMatchService.MatchReport report = jdMatchService.analyze(resume.content(), jd.content());
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("resumeId", resume.id());
        out.put("resumeFilename", resume.filename());
        out.put("jdTitle", jd.title());
        out.put("matchScore", report.matchScore());
        out.put("matchedKeywords", report.matchedKeywords());
        out.put("missingKeywords", report.missingKeywords());
        out.put("summary", report.summary());
        return out;
    }

    @GetMapping("/interview/{conversationId}")
    public Map<String, Object> getInterviewStatus(
            @PathVariable String conversationId,
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        return mockInterviewService.getStatusView(ownerId + ":" + conversationId);
    }

    /**
     * 一键载入内置示例简历与目标 JD，方便面试演示或首次零准备体验。
     */
    @PostMapping("/demo/load")
    public Map<String, Object> loadDemoData(
            @RequestHeader(value = SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        String sampleResume = """
                林墨 | Java 后端 / AI 应用开发工程师（3年经验）
                邮箱：linmo@example.com | 坐标：杭州

                【专业技能】
                - 后端基础：熟练掌握 Java 17、JVM 调优、JUC 并发编程、Spring Boot 3、Spring MVC、MyBatis
                - 中间件与存储：熟悉 MySQL 索引优化与事务隔离、Redis 缓存架构、PostgreSQL（pgvector）
                - AI 与大模型应用：熟悉 Spring AI、RAG 知识库架构、Prompt Engineering、Function Calling / Agent 工具编排
                - 工程工具：熟练使用 Git、Docker、Maven、Linux，具备单元测试与接口排查能力

                【工作与项目经历】
                1. 企业智能知识库与求职 Agent 系统（DocMind） | 核心开发（2025.06 - 至今）
                   - 基于 Spring Boot 3 + Spring AI 搭建 RAG 与 Agent 平台，支持 PDF/DOCX 文档解析与流式问答。
                   - 针对纯向量检索对专有名词召回差的问题，自研中文单字+二元组 BM25 索引，结合向量召回与 RRF 融合及 Rerank 精排，检索 Top3 准确率显著提升。
                   - 设计结构化 SSE 事件流（tool_start / tool_end / token），实时透出 Agent 工具调用链路与耗时。

                2. 订单履约与库存中台服务 | 后端开发工程师（2023.07 - 2025.05）
                   - 负责订单创建、状态机流转及库存扣减核心接口开发，使用 Redis 分布式锁与乐观锁防止超卖。
                   - 优化慢 SQL 与联合索引，将高峰期订单查询接口 P99 延迟从 480ms 降至 95ms。

                【教育背景】
                某本科院校 | 软件工程 | 本科（2019 - 2023）
                """;
        String sampleJdTitle = "Java 后端 / AI Agent 应用开发工程师";
        String sampleJd = """
                岗位职责：
                1. 负责企业级 AI Agent 与 RAG 知识库系统的架构设计与后端开发；
                2. 深入优化文档解析、混合检索、Rerank 精排及多工具编排（Function Calling / MCP）能力；
                3. 负责高并发业务接口的性能优化、可观测性建设及容器化部署。

                任职要求：
                1. 扎实的 Java 基础，熟练掌握 Spring Boot、Spring AI、JVM、高并发与分布式系统设计；
                2. 熟悉 MySQL、Redis、PostgreSQL（pgvector），有 Kafka 或 RocketMQ 消息队列实战经验；
                3. 熟悉 LLM、RAG、Agent、Prompt Engineering，有实际大模型落地项目经验；
                4. 熟悉 Docker、Kubernetes、CI/CD 流程，具备良好的单元测试习惯与系统设计能力。
                """;

        Resource res = new ByteArrayResource(sampleResume.getBytes(java.nio.charset.StandardCharsets.UTF_8)) {
            @Override
            public String getFilename() {
                return "示例简历-林墨-Java与AI开发.md";
            }
        };
        IngestService.IngestResult ingested = ingestService.ingestWithText(res, ownerId);
        ResumeRecord record = resumeStore.saveResume(ownerId, "示例简历-林墨-Java与AI开发.md", ingested.fullText(), ingested.chunks());
        TargetJd jd = resumeStore.saveTargetJd(ownerId, sampleJdTitle, sampleJd);
        return Map.of("resume", toSummary(record), "jd", jd);
    }

    private Map<String, Object> toSummary(ResumeRecord r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.id());
        m.put("filename", r.filename());
        m.put("uploadedAt", r.uploadedAt());
        m.put("charCount", r.content().length());
        m.put("chunks", r.chunks());
        m.put("preview", r.preview(120));
        return m;
    }
}
