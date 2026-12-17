package com.example.docmind.service;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Service;

/**
 * 状态化的模拟面试引擎：按会话维护面试轮次、考察维度、每轮打分与点评，支持生成结构化评估数据。
 */
@Service
public class MockInterviewService {

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    public record InterviewTurn(
            int round,
            String dimension,
            String question,
            String candidateSummary,
            int score,
            String feedback
    ) {}

    public static class InterviewSession {
        private final String conversationId;
        private final String targetRole;
        private final String resumeId;
        private final int maxRounds;
        private final String startedAt;
        private volatile long lastTouchedAt;
        private boolean active;
        private final List<InterviewTurn> turns = new ArrayList<>();

        public InterviewSession(String conversationId, String targetRole, String resumeId, int maxRounds) {
            this.conversationId = conversationId;
            this.targetRole = targetRole;
            this.resumeId = resumeId;
            this.maxRounds = Math.max(1, Math.min(maxRounds, 10));
            this.startedAt = LocalDateTime.now().format(FMT);
            this.lastTouchedAt = System.currentTimeMillis();
            this.active = true;
        }

        public String getConversationId() { return conversationId; }
        public String getTargetRole() { return targetRole; }
        public String getResumeId() { return resumeId; }
        public int getMaxRounds() { return maxRounds; }
        public String getStartedAt() { return startedAt; }
        public long getLastTouchedAt() { return lastTouchedAt; }
        public void touch() { this.lastTouchedAt = System.currentTimeMillis(); }
        public synchronized boolean isActive() { return active; }
        public synchronized void finish() { this.active = false; touch(); }

        public synchronized InterviewTurn addTurn(String dimension, String question, String candidateSummary,
                                                  int score, String feedback) {
            touch();
            int clampedScore = Math.max(1, Math.min(score, 10));
            InterviewTurn turn = new InterviewTurn(
                    turns.size() + 1,
                    (dimension == null || dimension.isBlank()) ? "综合考察" : dimension,
                    question == null ? "" : question,
                    candidateSummary == null ? "" : candidateSummary,
                    clampedScore,
                    feedback == null ? "" : feedback
            );
            turns.add(turn);
            if (turns.size() >= maxRounds) {
                this.active = false;
            }
            return turn;
        }

        public synchronized List<InterviewTurn> getTurns() {
            return List.copyOf(turns);
        }

        public synchronized double averageScore() {
            if (turns.isEmpty()) {
                return 0.0;
            }
            return Math.round(turns.stream().mapToInt(InterviewTurn::score).average().orElse(0.0) * 10.0) / 10.0;
        }
    }

    private static final long SESSION_TTL_MS = 24L * 60 * 60 * 1000;
    private static final int MAX_SESSIONS = 500;

    private final Map<String, InterviewSession> sessions = new ConcurrentHashMap<>();

    public InterviewSession startSession(String conversationId, String targetRole, String resumeId, int maxRounds) {
        evictExpiredSessions();
        String role = (targetRole == null || targetRole.isBlank()) ? "目标研发岗位" : targetRole.trim();
        int rounds = maxRounds <= 0 ? 5 : maxRounds;
        InterviewSession session = new InterviewSession(conversationId, role, resumeId, rounds);
        sessions.put(conversationId, session);
        return session;
    }

    public InterviewTurn recordTurn(String conversationId, String dimension, String question,
                                    String candidateSummary, int score, String feedback) {
        evictExpiredSessions();
        InterviewSession session = sessions.computeIfAbsent(
                conversationId, id -> new InterviewSession(id, "目标研发岗位", "", 5));
        return session.addTurn(dimension, question, candidateSummary, score, feedback);
    }

    public Optional<InterviewSession> getSession(String conversationId) {
        InterviewSession session = sessions.get(conversationId);
        if (session != null && isExpired(session, System.currentTimeMillis())) {
            sessions.remove(conversationId, session);
            return Optional.empty();
        }
        return Optional.ofNullable(session);
    }

    public Optional<InterviewSession> finishSession(String conversationId) {
        InterviewSession session = sessions.get(conversationId);
        if (session != null) {
            session.finish();
        }
        return Optional.ofNullable(session);
    }

    private void evictExpiredSessions() {
        long now = System.currentTimeMillis();
        sessions.entrySet().removeIf(e -> isExpired(e.getValue(), now));
        if (sessions.size() > MAX_SESSIONS) {
            sessions.entrySet().stream()
                    .sorted(java.util.Comparator.comparingLong(e -> e.getValue().getLastTouchedAt()))
                    .limit(sessions.size() - MAX_SESSIONS)
                    .map(Map.Entry::getKey)
                    .toList()
                    .forEach(sessions::remove);
        }
    }

    private boolean isExpired(InterviewSession session, long now) {
        return now - session.getLastTouchedAt() > SESSION_TTL_MS;
    }

    public Map<String, Object> getStatusView(String conversationId) {
        InterviewSession s = sessions.get(conversationId);
        if (s == null) {
            return Map.of("exists", false);
        }
        List<InterviewTurn> turns = s.getTurns();
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("exists", true);
        out.put("active", s.isActive());
        out.put("targetRole", s.getTargetRole());
        out.put("completedRounds", turns.size());
        out.put("maxRounds", s.getMaxRounds());
        out.put("averageScore", s.averageScore());
        out.put("startedAt", s.getStartedAt());
        out.put("turns", turns);
        return out;
    }
}
