package com.example.docmind.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 公网防刷单 IP 滑动窗口限流过滤器（保护 DashScope API 额度不被爬虫或高频请求刷光）。
 */
@Component
public class PublicRateLimitFilter extends OncePerRequestFilter {

    private final int chatRpm;
    private final int uploadRpm;
    private final ConcurrentHashMap<String, Deque<Long>> windows = new ConcurrentHashMap<>();

    public PublicRateLimitFilter(
            @Value("${docmind.ratelimit.chat-rpm:12}") int chatRpm,
            @Value("${docmind.ratelimit.upload-rpm:5}") int uploadRpm) {
        this.chatRpm = chatRpm;
        this.uploadRpm = uploadRpm;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            filterChain.doFilter(request, response);
            return;
        }
        String uri = request.getRequestURI();
        int limit = 0;
        String bucket = null;
        if (uri.startsWith("/api/chat")) {
            limit = chatRpm;
            bucket = "chat";
        } else if (uri.startsWith("/api/resumes/upload") || uri.startsWith("/api/ingest")) {
            limit = uploadRpm;
            bucket = "upload";
        }

        if (limit > 0 && bucket != null && !allow(clientIp(request) + ":" + bucket, limit)) {
            response.setStatus(429);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"error\":\"请求过于频繁，请 1 分钟后再试\"}");
            return;
        }
        filterChain.doFilter(request, response);
    }

    boolean allow(String key, int limit) {
        long now = System.currentTimeMillis();
        long cutoff = now - 60_000L;
        Deque<Long> q = windows.computeIfAbsent(key, k -> new ArrayDeque<>());
        synchronized (q) {
            while (!q.isEmpty() && q.peekFirst() < cutoff) {
                q.pollFirst();
            }
            if (q.size() >= limit) {
                return false;
            }
            q.addLast(now);
            return true;
        }
    }

    private String clientIp(HttpServletRequest req) {
        String xff = req.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            return xff.split(",")[0].trim();
        }
        String xri = req.getHeader("X-Real-IP");
        if (xri != null && !xri.isBlank()) {
            return xri.trim();
        }
        return req.getRemoteAddr() != null ? req.getRemoteAddr() : "unknown";
    }
}
