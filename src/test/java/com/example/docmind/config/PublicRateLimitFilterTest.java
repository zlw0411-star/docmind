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
}
