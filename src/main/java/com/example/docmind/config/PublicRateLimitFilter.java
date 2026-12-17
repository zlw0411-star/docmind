package com.example.docmind.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 公网防刷单 IP 滑动窗口限流过滤器（保护 DashScope API 额度不被爬虫或高频请求刷光）。
 * 仅在请求来自本机/内网可信反代时采信 X-Real-IP / X-Forwarded-For，防止公网直连伪造请求头绕过限流；
 * 同时定期清理过期窗口键，防止长期运行内存泄漏。
 */
@Component
public class PublicRateLimitFilter extends OncePerRequestFilter {

    private static final int CLEANUP_EVERY_N_CALLS = 128;
    private static final int MAX_TRACKED_KEYS = 4096;

    private final int chatRpm;
    private final int uploadRpm;
    private final boolean trustProxyHeaders;
    private final ConcurrentHashMap<String, Deque<Long>> windows = new ConcurrentHashMap<>();
    private final AtomicInteger calls = new AtomicInteger();

    public PublicRateLimitFilter(int chatRpm, int uploadRpm) {
        this(chatRpm, uploadRpm, true);
    }

    @Autowired
    public PublicRateLimitFilter(
            @Value("${docmind.ratelimit.chat-rpm:12}") int chatRpm,
            @Value("${docmind.ratelimit.upload-rpm:5}") int uploadRpm,
            @Value("${docmind.ratelimit.trust-proxy-headers:true}") boolean trustProxyHeaders) {
        this.chatRpm = chatRpm;
        this.uploadRpm = uploadRpm;
        this.trustProxyHeaders = trustProxyHeaders;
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
        } else if (uri.startsWith("/api/resumes/upload")
                || uri.startsWith("/api/ingest")
                || uri.startsWith("/api/demo/load")) {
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
        if (calls.incrementAndGet() % CLEANUP_EVERY_N_CALLS == 0 || windows.size() > MAX_TRACKED_KEYS) {
            evictExpired(cutoff);
        }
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

    void evictExpired(long cutoff) {
        windows.entrySet().removeIf(entry -> {
            Deque<Long> q = entry.getValue();
            synchronized (q) {
                while (!q.isEmpty() && q.peekFirst() < cutoff) {
                    q.pollFirst();
                }
                return q.isEmpty();
            }
        });
    }

    int trackedKeyCount() {
        return windows.size();
    }

    private String clientIp(HttpServletRequest req) {
        String remote = req.getRemoteAddr() != null ? req.getRemoteAddr().trim() : "unknown";
        if (trustProxyHeaders && isTrustedProxy(remote)) {
            String xri = req.getHeader("X-Real-IP");
            if (xri != null && !xri.isBlank()) {
                return xri.trim();
            }
            String xff = req.getHeader("X-Forwarded-For");
            if (xff != null && !xff.isBlank()) {
                String[] hops = xff.split(",");
                // 从右向左取第一个非内网 IP，减少客户端伪造前缀绕过风险
                for (int i = hops.length - 1; i >= 0; i--) {
                    String candidate = hops[i].trim();
                    if (!candidate.isEmpty() && !isTrustedProxy(candidate)) {
                        return candidate;
                    }
                }
                return hops[0].trim();
            }
        }
        return remote;
    }

    private boolean isTrustedProxy(String ip) {
        if (ip == null || ip.isBlank()) {
            return false;
        }
        if ("127.0.0.1".equals(ip) || "::1".equals(ip) || "0:0:0:0:0:0:0:1".equals(ip) || "localhost".equalsIgnoreCase(ip)) {
            return true;
        }
        if (ip.startsWith("10.") || ip.startsWith("192.168.")) {
            return true;
        }
        if (ip.startsWith("172.")) {
            String[] parts = ip.split("\\.");
            if (parts.length == 4) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        return false;
    }
}
