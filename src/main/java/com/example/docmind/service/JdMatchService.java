package com.example.docmind.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.springframework.stereotype.Service;

/**
 * 确定性的 JD 与简历关键词匹配分析服务。
 * 用于在 Agent 推理前提供客观的技能覆盖率、命中项与缺失项，避免大模型凭空估分。
 */
@Service
public class JdMatchService {

    public record MatchReport(
            int matchScore,
            List<String> matchedKeywords,
            List<String> missingKeywords,
            String summary
    ) {}

    /** 常见技术栈 / 岗位能力词典（按长度降序优先匹配短语） */
    private static final List<String> SKILL_DICTIONARY = List.of(
            // AI / LLM / Agent
            "Spring AI", "LangChain", "LangGraph", "Function Calling", "Tool Calling",
            "Prompt Engineering", "RAG", "Agent", "MCP", "LLM", "Embedding", "Rerank",
            "pgvector", "Milvus", "PyTorch", "TensorFlow", "Transformers", "Fine-tuning",
            "大模型", "向量数据库", "混合检索", "知识库", "微调", "提示词",
            // Java / Backend
            "Spring Boot", "Spring Cloud", "Spring MVC", "MyBatis", "Hibernate", "Netty",
            "Java", "JVM", "JUC", "Maven", "Gradle", "gRPC", "RESTful", "SSE", "WebSocket",
            "微服务", "分布式", "高并发", "高可用", "性能优化", "系统设计", "消息队列", "设计模式",
            // Data / DB / Middleware
            "PostgreSQL", "MySQL", "Oracle", "MongoDB", "Redis", "Elasticsearch",
            "Kafka", "RocketMQ", "RabbitMQ", "Nacos", "Zookeeper", "Nginx", "ClickHouse",
            "Flink", "Spark", "Hadoop", "SQL",
            // Cloud / DevOps
            "Kubernetes", "Docker", "Linux", "CI/CD", "Jenkins", "Git", "AWS", "阿里云",
            "Prometheus", "Grafana", "链路追踪", "容器化",
            // Languages & Frontend
            "TypeScript", "JavaScript", "Python", "Go", "C++", "Rust",
            "React", "Vue", "Next.js", "Node.js", "HTML", "CSS",
            // General CS & Soft skills
            "数据结构", "算法", "计算机网络", "操作系统", "单元测试", "代码审查", "跨团队协作", "项目管理"
    );

    /** 常见技术缩写/同义词归一表（统一映射到标准词典项，避免 K8s/Kubernetes、Golang/Go 误判缺失） */
    private static final Map<String, List<String>> SKILL_ALIASES = Map.ofEntries(
            Map.entry("Kubernetes", List.of("Kubernetes", "K8s")),
            Map.entry("Elasticsearch", List.of("Elasticsearch", "ES")),
            Map.entry("PostgreSQL", List.of("PostgreSQL", "Postgres", "PG")),
            Map.entry("Go", List.of("Go", "Golang")),
            Map.entry("Spring Boot", List.of("Spring Boot", "SpringBoot")),
            Map.entry("Spring Cloud", List.of("Spring Cloud", "SpringCloud")),
            Map.entry("Spring AI", List.of("Spring AI", "SpringAI")),
            Map.entry("Node.js", List.of("Node.js", "NodeJS")),
            Map.entry("Vue", List.of("Vue", "Vue3", "Vue.js")),
            Map.entry("React", List.of("React", "React.js")),
            Map.entry("TypeScript", List.of("TypeScript", "TS")),
            Map.entry("JavaScript", List.of("JavaScript", "JS"))
    );

    private static final Pattern ENGLISH_TOKEN = Pattern.compile("(?<![A-Za-z0-9_+#.-])([A-Za-z][A-Za-z0-9_+#.-]{1,24})(?![A-Za-z0-9_+#.-])");

    public MatchReport analyze(String resumeText, String jdText) {
        String resume = resumeText == null ? "" : resumeText;
        String jd = jdText == null ? "" : jdText;

        Set<String> jdKeywords = extractKeywords(jd);
        if (jdKeywords.isEmpty()) {
            return new MatchReport(0, List.of(), List.of(), "目标 JD 中未提取到明确技能关键词，请补充更详细的岗位描述。");
        }

        List<String> matched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (String kw : jdKeywords) {
            if (matchesSkill(resume, kw)) {
                matched.add(kw);
            } else {
                missing.add(kw);
            }
        }

        int score = (int) Math.round((matched.size() * 100.0) / jdKeywords.size());
        String summary = String.format(
                "共从 JD 提取 %d 项核心关键词，简历命中 %d 项（关键词匹配度 %d%%），缺失 %d 项。",
                jdKeywords.size(), matched.size(), score, missing.size()
        );
        return new MatchReport(score, matched, missing, summary);
    }

    public Set<String> extractKeywords(String text) {
        Set<String> found = new LinkedHashSet<>();
        if (text == null || text.isBlank()) {
            return found;
        }
        for (String skill : SKILL_DICTIONARY) {
            if (matchesSkill(text, skill)) {
                found.add(skill);
            }
        }
        return found;
    }

    private boolean matchesSkill(String text, String canonicalSkill) {
        List<String> variants = SKILL_ALIASES.get(canonicalSkill);
        if (variants == null) {
            return containsKeyword(text, canonicalSkill);
        }
        for (String variant : variants) {
            if (containsKeyword(text, variant)) {
                return true;
            }
        }
        return false;
    }

    private boolean containsKeyword(String text, String keyword) {
        if (text == null || text.isEmpty() || keyword == null || keyword.isEmpty()) {
            return false;
        }
        // 纯中文或包含中文的关键词直接子串匹配
        if (keyword.chars().anyMatch(ch -> ch >= 0x4E00 && ch <= 0x9FA5)) {
            return text.contains(keyword);
        }
        // 含空格或特殊符号的英文词组（如 Spring Boot, C++, CI/CD）做不区分大小写边界匹配
        String lowerText = text.toLowerCase(Locale.ROOT);
        String lowerKw = keyword.toLowerCase(Locale.ROOT);
        if (lowerKw.contains(" ") || lowerKw.contains("+") || lowerKw.contains("/") || lowerKw.contains(".")) {
            return lowerText.contains(lowerKw);
        }
        // 单词做词边界匹配，避免 "Go" 误匹配 "Google" 或 "Java" 误匹配 "JavaScript"
        Matcher m = ENGLISH_TOKEN.matcher(text);
        while (m.find()) {
            if (m.group(1).equalsIgnoreCase(keyword)) {
                return true;
            }
        }
        return false;
    }
}
