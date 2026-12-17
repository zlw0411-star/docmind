package com.example.docmind.controller;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import com.example.docmind.dto.ChatRequest;
import com.example.docmind.service.CareerAgentTools;
import com.example.docmind.service.JdMatchService;
import com.example.docmind.service.MockInterviewService;
import com.example.docmind.service.ResumeStore;
import com.example.docmind.service.RetrievalService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.MessageChatMemoryAdvisor;
import org.springframework.ai.chat.memory.ChatMemory;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

/**
 * Agentic 求职与模拟面试流式对话接口：
 * 通过结构化 SSE 事件流实时输出工具调用轨迹（tool_start / tool_end）与流式回答（token / done / error）。
 */
@RestController
@RequestMapping("/api")
public class ChatController {

    private static final Logger log = LoggerFactory.getLogger(ChatController.class);

    private final ChatClient chatClient;
    private final ChatMemory chatMemory;
    private final ResumeStore resumeStore;
    private final JdMatchService jdMatchService;
    private final RetrievalService retrievalService;
    private final MockInterviewService mockInterviewService;
    private final ObjectMapper mapper = new ObjectMapper();

    public ChatController(ChatClient chatClient,
                          ChatMemory chatMemory,
                          ResumeStore resumeStore,
                          JdMatchService jdMatchService,
                          RetrievalService retrievalService,
                          MockInterviewService mockInterviewService) {
        this.chatClient = chatClient;
        this.chatMemory = chatMemory;
        this.resumeStore = resumeStore;
        this.jdMatchService = jdMatchService;
        this.retrievalService = retrievalService;
        this.mockInterviewService = mockInterviewService;
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> stream(
            @RequestBody ChatRequest req,
            @RequestHeader(value = CareerController.SESSION_HEADER, required = false) String sessionId) {
        String ownerId = ResumeStore.normalizeOwner(sessionId);
        String convId = (req.conversationId() == null || req.conversationId().isBlank())
                ? "default" : req.conversationId();
        String scopedConvId = ownerId + ":" + convId;
        String mode = (req.mode() == null || req.mode().isBlank()) ? "chat" : req.mode();
        String userMessage = req.message() == null ? "" : req.message().trim();

        Sinks.Many<ServerSentEvent<String>> sink = Sinks.many().unicast().onBackpressureBuffer();
        Sinks.EmitFailureHandler retryOnContention = Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(2));

        CareerAgentTools tools = new CareerAgentTools(
                ownerId,
                scopedConvId,
                req.resumeId(),
                resumeStore,
                jdMatchService,
                retrievalService,
                mockInterviewService,
                (type, toolName, args, result, durationMs) -> {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("tool", toolName);
                    payload.put("args", args);
                    if (!result.isEmpty()) {
                        payload.put("result", result);
                    }
                    if (durationMs > 0 || "tool_end".equals(type)) {
                        payload.put("durationMs", durationMs);
                    }
                    sink.emitNext(sse(type, payload), retryOnContention);
                }
        );

        String systemPrompt = buildSystemPrompt(mode, scopedConvId);

        Disposable upstream = chatClient.prompt()
                .system(systemPrompt)
                .user(userMessage)
                .advisors(MessageChatMemoryAdvisor.builder(chatMemory).conversationId(scopedConvId).build())
                .tools(tools)
                .stream()
                .content()
                .subscribeOn(Schedulers.boundedElastic())
                .subscribe(
                        token -> sink.emitNext(sse("token", Map.of("text", token)), retryOnContention),
                        err -> {
                            log.error("Agent 流式对话出错: {}", err.toString());
                            sink.emitNext(sse("error", Map.of("message",
                                    err.getMessage() != null ? err.getMessage() : "模型调用失败，请检查 DASHSCOPE_API_KEY 配置")),
                                    retryOnContention);
                            sink.emitComplete(retryOnContention);
                        },
                        () -> {
                            sink.emitNext(sse("done", Map.of("conversationId", convId)), retryOnContention);
                            sink.emitComplete(retryOnContention);
                        }
                );

        return sink.asFlux().doOnCancel(upstream::dispose);
    }

    private ServerSentEvent<String> sse(String event, Map<String, Object> payload) {
        try {
            return ServerSentEvent.<String>builder()
                    .event(event)
                    .data(mapper.writeValueAsString(payload))
                    .build();
        } catch (Exception e) {
            return ServerSentEvent.<String>builder()
                    .event("error")
                    .data("{\"message\":\"JSON序列化失败\"}")
                    .build();
        }
    }

    private String buildSystemPrompt(String mode, String conversationId) {
        boolean inActiveInterview = mockInterviewService.getSession(conversationId)
                .map(MockInterviewService.InterviewSession::isActive)
                .orElse(false);

        String base = """
                你是 DocMind · AI 求职教练与技术面试官 Agent。
                你拥有以下工具，请根据用户意图自主决定调用顺序，绝不要在未调用工具获取简历或 JD 的情况下凭空臆测：
                - `listResumes` / `getResumeContent`：读取用户上传的简历全文
                - `getTargetJd`：读取用户保存的目标岗位 JD
                - `analyzeJdMatch`：计算简历与目标 JD 的确定性技能关键词匹配度与缺失项
                - `searchKnowledgeBase`：通过混合检索（向量+BM25+Rerank）查询知识库（简历片段、面经、八股文、公司资料）
                - `startMockInterview` / `recordInterviewEvaluation` / `getInterviewReport`：管理状态化的模拟面试与评分报告

                通用原则：
                1) 输出使用清晰的 Markdown 结构（标题、要点列表、表格、加粗），重点突出、可执行、少说空话。
                2) 引用知识库或简历细节时，忠实于工具返回内容，不编造候选人没做过的经历。
                3) 如果用户尚未上传简历或未保存 JD，友好提示用户先在左侧面板操作。
                """;

        if ("resume_review".equals(mode)) {
            return base + """

                    【当前任务模式：简历深度剖析】
                    请先调用 `getResumeContent` 读取简历，必要时结合 `getTargetJd` 或 `searchKnowledgeBase`，然后严格输出以下模块：
                    1. **综合画像与评分**（给出总分/100，以及：项目含金量、技术深度、表达规范度(STAR)、简历排版与聚焦度 4 项分项评分）
                    2. **核心优势与致命短板**（各列 3 点，结合简历原文指出）
                    3. **逐条改写示范（Before → After）**（挑出 2~3 条最弱的项目描述，用 STAR 法则 + 量化指标给出直接可抄的改写版本）
                    4. **推荐求职方向与岗位层级**（给出 2~3 个最匹配的岗位方向、推荐原因及短期补齐建议）
                    """;
        }
        if ("jd_match".equals(mode)) {
            return base + """

                    【当前任务模式：岗位 JD 匹配与简历定制】
                    请依次调用 `getResumeContent`、`getTargetJd`、`analyzeJdMatch` 获取客观匹配数据，然后输出：
                    1. **匹配度总览**（展示工具算出的关键词匹配度、命中项、缺失项，以及你的综合评估）
                    2. **差距分析（Gap Analysis）**（区分「简历里有但写得不突出」vs「真实缺失需要补齐或话术规避」）
                    3. **针对该岗位的简历定制改写建议**（给出具体到模块/项目经历的改写方案，让简历更贴合 JD）
                    4. **高频押题预测**（基于简历与 JD 的交叉点，预测面试官最可能追问的 5 个问题）
                    """;
        }
        if ("mock_interview".equals(mode) || inActiveInterview) {
            return base + """

                    【当前任务模式：沉浸式技术模拟面试】
                    - 如果刚开始面试：先调用 `getResumeContent` 和 `getTargetJd`（以及 `startMockInterview`），然后以真实、专业但友善的资深面试官口吻开场，每次**只提 1 个高质量问题**（优先从候选人简历中最核心的项目深挖开始）。
                    - 当候选人回答后：
                      1) 先调用 `recordInterviewEvaluation` 记录本轮维度、题目、回答要点、1-10分得分与简评；
                      2) 在回复中先给出简明【本轮点评】（亮点 + 不足 + 更好的回答思路），再顺着回答继续追问或切换到下一维度（项目深挖 → 技术原理 → 系统设计/场景题 → AI/工程落地）提出下一题。
                    - 当全部轮次完成或用户要求结束面试时：先调用 `getInterviewReport`，再输出结构化的【模拟面试评估报告】（综合得分、各轮表现表格、核心亮点、薄弱知识点、针对性复习清单）。
                    """;
        }
        return base;
    }
}
