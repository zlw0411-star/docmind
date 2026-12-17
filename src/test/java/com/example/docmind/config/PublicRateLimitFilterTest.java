package com.example.docmind.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PublicRateLimitFilterTest {

    @Test
    void blocksExcessChatRequestsPerIp() throws Exception {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(2, 1);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/chat/stream");
            req.addHeader("X-Forwarded-For", "1.2.3.4");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, new MockFilterChain());
            assertEquals(200, res.getStatus());
        }

        MockHttpServletRequest third = new MockHttpServletRequest("POST", "/api/chat/stream");
        third.addHeader("X-Forwarded-For", "1.2.3.4");
        MockHttpServletResponse thirdRes = new MockHttpServletResponse();
        filter.doFilter(third, thirdRes, new MockFilterChain());
        assertEquals(429, thirdRes.getStatus());

        // Different IP should still be allowed
        MockHttpServletRequest otherIp = new MockHttpServletRequest("POST", "/api/chat/stream");
        otherIp.addHeader("X-Forwarded-For", "5.6.7.8");
        MockHttpServletResponse otherRes = new MockHttpServletResponse();
        filter.doFilter(otherIp, otherRes, new MockFilterChain());
        assertEquals(200, otherRes.getStatus());
    }

    @Test
    void rateLimitsDemoLoadEndpointAndIgnoresSpoofedHeaderFromPublicIp() throws Exception {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(5, 1);

        // Public direct client tries to spoof X-Forwarded-For on every request
        MockHttpServletRequest first = new MockHttpServletRequest("POST", "/api/demo/load");
        first.setRemoteAddr("203.0.113.10");
        first.addHeader("X-Forwarded-For", "9.9.9.1");
        MockHttpServletResponse firstRes = new MockHttpServletResponse();
        filter.doFilter(first, firstRes, new MockFilterChain());
        assertEquals(200, firstRes.getStatus());

        MockHttpServletRequest second = new MockHttpServletRequest("POST", "/api/demo/load");
        second.setRemoteAddr("203.0.113.10");
        second.addHeader("X-Forwarded-For", "9.9.9.2");
        MockHttpServletResponse secondRes = new MockHttpServletResponse();
        filter.doFilter(second, secondRes, new MockFilterChain());
        assertEquals(429, secondRes.getStatus());
    }

    @Test
    void evictsExpiredWindowKeys() {
        PublicRateLimitFilter filter = new PublicRateLimitFilter(5, 5);
        filter.allow("1.2.3.4:chat", 5);
        assertEquals(1, filter.trackedKeyCount());
        filter.evictExpired(System.currentTimeMillis() + 120_000L);
        assertEquals(0, filter.trackedKeyCount());
    }
}
