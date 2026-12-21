package pe.edu.utp.coronyx.backend;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;
import pe.edu.utp.coronyx.backend.security.ApiRateLimitFilter;

import static org.junit.jupiter.api.Assertions.*;

class ApiRateLimitFilterTest {

    @Test
    void blocksFailedLoginBruteForceWithoutBlockingSuccessfulLogins() throws Exception {
        ApiRateLimitFilter filter = new ApiRateLimitFilter();
        ReflectionTestUtils.setField(filter, "enabled", true);
        ReflectionTestUtils.setField(filter, "loginLimitPerMinute", 2);
        ReflectionTestUtils.setField(filter, "corovozLimitPerMinute", 3);

        FilterChain okChain = (req, res) -> ((MockHttpServletResponse) res).setStatus(200);
        FilterChain failChain = (req, res) -> ((MockHttpServletResponse) res).setStatus(401);

        // 5 successful logins from same clinic IP must never be blocked
        for (int i = 0; i < 5; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr("10.0.0.5");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, okChain);
            assertEquals(200, res.getStatus());
        }

        // 2 failed logins allowed, 3rd returns 429 with Retry-After
        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/auth/login");
            req.setRemoteAddr("10.0.0.99");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, failChain);
            assertEquals(401, res.getStatus());
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/v1/auth/login");
        blockedReq.setRemoteAddr("10.0.0.99");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedRes, failChain);
        assertEquals(429, blockedRes.getStatus());
        assertNotNull(blockedRes.getHeader("Retry-After"));
    }

    @Test
    void blocksExcessiveCoroVozLiveRequests() throws Exception {
        ApiRateLimitFilter filter = new ApiRateLimitFilter();
        ReflectionTestUtils.setField(filter, "enabled", true);
        ReflectionTestUtils.setField(filter, "loginLimitPerMinute", 15);
        ReflectionTestUtils.setField(filter, "corovozLimitPerMinute", 2);

        FilterChain okChain = (req, res) -> ((MockHttpServletResponse) res).setStatus(200);

        for (int i = 0; i < 2; i++) {
            MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/v1/corovoz/live/reason");
            req.setRemoteAddr("10.0.0.42");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req, res, okChain);
            assertEquals(200, res.getStatus());
        }

        MockHttpServletRequest blockedReq = new MockHttpServletRequest("POST", "/api/v1/corovoz/live/reason");
        blockedReq.setRemoteAddr("10.0.0.42");
        MockHttpServletResponse blockedRes = new MockHttpServletResponse();
        filter.doFilter(blockedReq, blockedRes, okChain);
        assertEquals(429, blockedRes.getStatus());
    }
}
