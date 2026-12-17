package com.example.docmind.service;

import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import com.example.docmind.model.ResumeRecord;
import com.example.docmind.model.TargetJd;
import org.springframework.ai.document.Document;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * 求职与模拟面试 Agent 工具集（按请求实例化，支持将工具调用轨迹实时推送给 SSE）。
 */
public class CareerAgentTools {

    @FunctionalInterface
    public interface ToolEventListener {
        void onEvent(String type, String toolName, String argsSummary, String resultSummary, long durationMs);
    }

    private final String ownerId;
    private final String conversationId;
    private final String activeResumeId;
    private final ResumeStore resumeStore;
    private final JdMatchService jdMatchService;
    private final RetrievalService retrievalService;
    private final MockInterviewService mockInterviewService;
    private final ToolEventListener listener;

    public CareerAgentTools(String conversationId,
                            String activeResumeId,
                            ResumeStore resumeStore,
                            JdMatchService jdMatchService,
                            RetrievalService retrievalService,
                            MockInterviewService mockInterviewService,
                            ToolEventListener listener) {
        this(ResumeStore.DEFAULT_OWNER, conversationId, activeResumeId, resumeStore,
                jdMatchService, retrievalService, mockInterviewService, listener);
    }

    public CareerAgentTools(String ownerId,
                            String conversationId,
                            String activeResumeId,
                            ResumeStore resumeStore,
                            JdMatchService jdMatchService,
                            RetrievalService retrievalService,
                            MockInterviewService mockInterviewService,
                            ToolEventListener listener) {
        this.ownerId = ResumeStore.normalizeOwner(ownerId);
        this.conversationId = conversationId;
        this.activeResumeId = activeResumeId;
        this.resumeStore = resumeStore;
        this.jdMatchService = jdMatchService;
        this.retrievalService = retrievalService;
        this.mockInterviewService = mockInterviewService;
        this.listener = listener;
    }

    @Tool(description = "列出用户已上传的所有简历（包含ID、文件名、字数、上传时间）")
    public String listResumes() {
        return runTool("listResumes", "", () -> {
            List<ResumeRecord> list = resumeStore.listResumes(ownerId);
            if (list.isEmpty()) {
                return "当前尚未上传任何简历。";
            }
            return list.stream()
                    .map(r -> String.format("- ID:%s | 文件:%s | 字数:%d | 上传时间:%s",
                            r.id(), r.filename(), r.content().length(), r.uploadedAt()))
                    .collect(Collectors.joining("\n"));
        });
    }

    @Tool(description = "读取简历的完整文本内容。若不传 resumeId 或为空，则读取当前选中的最新简历")
    public String getResumeContent(
            @ToolParam(description = "简历ID，可为空字符串表示读取当前选中简历", required = false) String resumeId) {
        String resolvedId = (resumeId == null || resumeId.isBlank()) ? activeResumeId : resumeId;
        return runTool("getResumeContent", "resumeId=" + (resolvedId == null ? "latest" : resolvedId), () -> {
            Optional<ResumeRecord> opt = resumeStore.getResume(ownerId, resolvedId);
            if (opt.isEmpty()) {
                return "未找到简历，请提醒用户先在左侧上传简历（支持 PDF/DOCX/TXT/MD）。";
            }
            ResumeRecord r = opt.get();
            String content = r.content();
            // 防止超长简历撑爆上下文，保留前 8000 字符
            if (content.length() > 8000) {
                content = content.substring(0, 8000) + "\n...(内容过长已截断，可用 searchKnowledgeBase 检索细节)";
            }
            return String.format("【简历文件名】%s (ID: %s)\n【简历正文】\n%s", r.filename(), r.id(), content);
        });
    }

    @Tool(description = "读取用户保存的目标岗位 JD（岗位名称与岗位要求）")
    public String getTargetJd() {
        return runTool("getTargetJd", "", () -> resumeStore.getTargetJd(ownerId)
                .map(jd -> String.format("【目标岗位】%s\n【更新时间】%s\n【岗位要求】\n%s",
                        jd.title(), jd.updatedAt(), jd.content()))
                .orElse("用户尚未保存目标岗位 JD，可提醒用户在左侧填写并保存目标岗位 JD。"));
    }

    @Tool(description = "对当前简历与目标岗位 JD 执行确定性关键词覆盖率分析，返回匹配得分、命中关键词与缺失关键词")
    public String analyzeJdMatch(
            @ToolParam(description = "简历ID，可为空表示当前选中简历", required = false) String resumeId) {
        String resolvedId = (resumeId == null || resumeId.isBlank()) ? activeResumeId : resumeId;
        return runTool("analyzeJdMatch", "resumeId=" + (resolvedId == null ? "latest" : resolvedId), () -> {
            Optional<ResumeRecord> rOpt = resumeStore.getResume(ownerId, resolvedId);
            if (rOpt.isEmpty()) {
                return "无法匹配：尚未上传简历。";
            }
            Optional<TargetJd> jdOpt = resumeStore.getTargetJd(ownerId);
            if (jdOpt.isEmpty()) {
                return "无法匹配：尚未保存目标岗位 JD。";
            }
            JdMatchService.MatchReport report = jdMatchService.analyze(rOpt.get().content(), jdOpt.get().content());
            return String.format(
                    "【匹配结果】%s\n【简历】%s\n【目标岗位】%s\n【关键词匹配度】%d%%\n【已命中关键词】%s\n【缺失关键词】%s",
                    report.summary(),
                    rOpt.get().filename(),
                    jdOpt.get().title(),
                    report.matchScore(),
                    report.matchedKeywords().isEmpty() ? "无" : String.join("、", report.matchedKeywords()),
                    report.missingKeywords().isEmpty() ? "无" : String.join("、", report.missingKeywords())
            );
        });
    }

    @Tool(description = "在企业/求职知识库（含简历切片、已上传的面经、八股文或公司资料）中执行混合检索（向量+BM25+Rerank），返回最相关的参考片段")
    public String searchKnowledgeBase(
            @ToolParam(description = "检索查询词，建议提炼关键技术名词或问题") String query) {
        return runTool("searchKnowledgeBase", "query=" + query, () -> {
            List<Document> docs = retrievalService.retrieve(query, ownerId);
            if (docs.isEmpty()) {
                return "知识库中未检索到相关内容。";
            }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < docs.size(); i++) {
                Document d = docs.get(i);
                Object src = d.getMetadata().getOrDefault("source", "未知来源");
                sb.append('[').append(i + 1).append("] (来源: ").append(src).append(") ")
                  .append(d.getText()).append("\n\n");
            }
            return sb.toString().trim();
        });
    }

    @Tool(description = "开启或重置当前会话的模拟面试，设定目标岗位与总轮次（默认5轮）")
    public String startMockInterview(
            @ToolParam(description = "目标面试岗位名称") String targetRole,
            @ToolParam(description = "面试总轮次，通常为 5", required = false) Integer maxRounds) {
        int rounds = (maxRounds == null || maxRounds <= 0) ? 5 : maxRounds;
        return runTool("startMockInterview", "role=" + targetRole + ", rounds=" + rounds, () -> {
            MockInterviewService.InterviewSession session =
                    mockInterviewService.startSession(conversationId, targetRole, activeResumeId, rounds);
            return String.format("已开启模拟面试！岗位：%s，计划共 %d 轮（建议覆盖：项目深挖、核心技术基础、系统设计/场景题、工程实践/反问）。请提出第 1 题。",
                    session.getTargetRole(), session.getMaxRounds());
        });
    }

    @Tool(description = "在模拟面试中，记录候选人上一轮回答的考察维度、题目、回答要点、1-10分打分和简评")
    public String recordInterviewEvaluation(
            @ToolParam(description = "考察维度，如：项目深挖 / Java基础 / 系统设计 / AI与Agent") String dimension,
            @ToolParam(description = "上一轮面试官提出的问题") String question,
            @ToolParam(description = "候选人回答的核心要点摘要") String candidateSummary,
            @ToolParam(description = "本轮得分，1到10的整数") int score,
            @ToolParam(description = "简短点评（亮点与不足）") String feedback) {
        return runTool("recordInterviewEvaluation", "dim=" + dimension + ", score=" + score + "/10", () -> {
            MockInterviewService.InterviewTurn turn = mockInterviewService.recordTurn(
                    conversationId, dimension, question, candidateSummary, score, feedback);
            MockInterviewService.InterviewSession session = mockInterviewService.getSession(conversationId).orElseThrow();
            String status = session.isActive()
                    ? String.format("已完成第 %d/%d 轮，当前均分 %.1f，请继续提出下一题。",
                    turn.round(), session.getMaxRounds(), session.averageScore())
                    : String.format("已完成全部 %d 轮面试，当前均分 %.1f，请直接输出最终模拟面试评估报告。",
                    session.getMaxRounds(), session.averageScore());
            return "已记录本轮评估：" + status;
        });
    }

    @Tool(description = "结束当前模拟面试并获取完整各轮得分与记录，用于生成最终结构化面试评估报告")
    public String getInterviewReport() {
        return runTool("getInterviewReport", "conversationId=" + conversationId, () -> {
            Optional<MockInterviewService.InterviewSession> opt = mockInterviewService.finishSession(conversationId);
            if (opt.isEmpty()) {
                return "当前会话尚未开始模拟面试，暂无评估记录。";
            }
            MockInterviewService.InterviewSession s = opt.get();
            List<MockInterviewService.InterviewTurn> turns = s.getTurns();
            if (turns.isEmpty()) {
                return "模拟面试已结束，但尚未记录任何问答轮次。";
            }
            StringBuilder sb = new StringBuilder();
            sb.append(String.format("【模拟面试汇总】岗位：%s | 完成轮次：%d/%d | 综合均分：%.1f/10\n",
                    s.getTargetRole(), turns.size(), s.getMaxRounds(), s.averageScore()));
            for (MockInterviewService.InterviewTurn t : turns) {
                sb.append(String.format("- 第%d轮 [%s] 得分:%d/10\n  题目:%s\n  回答要点:%s\n  点评:%s\n",
                        t.round(), t.dimension(), t.score(), t.question(), t.candidateSummary(), t.feedback()));
            }
            return sb.toString();
        });
    }

    private String runTool(String toolName, String argsSummary, Supplier<String> action) {
        emit("tool_start", toolName, argsSummary, "", 0);
        long start = System.currentTimeMillis();
        try {
            String result = action.get();
            long elapsed = System.currentTimeMillis() - start;
            emit("tool_end", toolName, argsSummary, summarize(result), elapsed);
            return result;
        } catch (Exception e) {
            long elapsed = System.currentTimeMillis() - start;
            String err = "工具执行失败: " + e.getMessage();
            emit("tool_end", toolName, argsSummary, err, elapsed);
            return err;
        }
    }

    private void emit(String type, String toolName, String args, String result, long durationMs) {
        if (listener != null) {
            listener.onEvent(type, toolName, args, result, durationMs);
        }
    }

    private String summarize(String text) {
        if (text == null) {
            return "";
        }
        String compact = text.replaceAll("\\s+", " ").trim();
        return compact.length() <= 140 ? compact : compact.substring(0, 140) + "...";
    }
}
