package com.ipback.web;

import com.ipback.core.IpResolver;
import com.ipback.core.TrustedProxies;
import com.ipback.ratelimit.RateLimiter;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

class RateLimitFilterTest {

    private final RequestChainResolver resolver =
            new RequestChainResolver(new IpResolver(TrustedProxies.parse("private")));

    private MockHttpServletRequest request(String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", uri);
        request.setRemoteAddr("172.18.0.5");
        request.setRemotePort(12345);
        return request;
    }

    @Test
    void rejectsWhenExhaustedAndSetsRateLimitHeaders() throws ServletException, IOException {
        RateLimiter limiter = new RateLimiter(2, fixedClock());
        RateLimitFilter filter = new RateLimitFilter(limiter, resolver);

        MockHttpServletResponse ok1 = pass(filter, "/ip");
        MockHttpServletResponse ok2 = pass(filter, "/ip");
        assertThat(ok1.getStatus()).isEqualTo(200);
        assertThat(ok1.getHeader("X-RateLimit-Limit")).isEqualTo("2");
        assertThat(ok1.getHeader("X-RateLimit-Remaining")).isEqualTo("1");
        assertThat(ok1.getHeader("X-RateLimit-Reset")).isNotBlank();
        assertThat(ok2.getHeader("X-RateLimit-Remaining")).isEqualTo("0");

        MockHttpServletResponse rejected = pass(filter, "/ip");
        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getHeader("Retry-After")).isEqualTo("30");
        assertThat(rejected.getHeader("X-RateLimit-Remaining")).isEqualTo("0");
        assertThat(rejected.getContentAsString()).contains("429").contains("2/minute");
        assertThat(rejected.getContentType()).contains("text/plain");
    }

    @Test
    void apiEndpointReturnsJsonOn429() throws ServletException, IOException {
        RateLimiter limiter = new RateLimiter(1, fixedClock());
        RateLimitFilter filter = new RateLimitFilter(limiter, resolver);

        pass(filter, "/api/ip");
        MockHttpServletResponse rejected = pass(filter, "/api/ip");
        assertThat(rejected.getStatus()).isEqualTo(429);
        assertThat(rejected.getContentType()).contains("application/json");
        assertThat(rejected.getContentAsString())
                .contains("\"status\":429")
                .contains("\"error\":\"too many requests\"")
                .contains("\"retryAfter\":60");
    }

    @Test
    void healthzStaticAssetsAndErrorAreNotLimited() throws ServletException, IOException {
        RateLimiter limiter = new RateLimiter(1, fixedClock());
        RateLimitFilter filter = new RateLimitFilter(limiter, resolver);

        // 耗尽 /ip 的额度
        pass(filter, "/ip");
        assertThat(pass(filter, "/ip").getStatus()).isEqualTo(429);

        // 健康检查、静态资源与 /error 全部豁免
        assertThat(pass(filter, "/healthz").getStatus()).isEqualTo(200);
        assertThat(pass(filter, "/assets/app.css").getStatus()).isEqualTo(200);
        assertThat(pass(filter, "/favicon.svg").getStatus()).isEqualTo(200);
        assertThat(pass(filter, "/error").getStatus()).isEqualTo(200);
    }

    @Test
    void disabledLimiterPassesEverything() throws ServletException, IOException {
        RateLimitFilter filter = new RateLimitFilter(new RateLimiter(0, fixedClock()), resolver);
        for (int i = 0; i < 10; i++) {
            assertThat(pass(filter, "/ip").getStatus()).isEqualTo(200);
        }
    }

    @Test
    void clientIpComesFromResolverNotRemoteAddrAndCachesOnRequest() throws ServletException, IOException {
        RateLimiter limiter = new RateLimiter(1, fixedClock());
        RateLimitFilter filter = new RateLimitFilter(limiter, resolver);

        MockHttpServletRequest first = request("/ip");
        first.addHeader("X-Forwarded-For", "203.0.113.7");
        MockHttpServletResponse r1 = new MockHttpServletResponse();
        filter.doFilter(first, r1, new MockFilterChain());
        assertThat(r1.getStatus()).isEqualTo(200);
        // 解析结果已缓存在 request attribute，控制器直接复用无需二次解析
        assertThat(first.getAttribute(RequestChainResolver.ATTR_CHAIN_RESULT)).isNotNull();

        MockHttpServletRequest second = request("/ip");
        second.addHeader("X-Forwarded-For", "203.0.113.7");
        MockHttpServletResponse r2 = new MockHttpServletResponse();
        filter.doFilter(second, r2, new MockFilterChain());
        assertThat(r2.getStatus()).isEqualTo(429);

        // 同一代理后的另一个客户端不受影响
        MockHttpServletRequest third = request("/ip");
        third.addHeader("X-Forwarded-For", "198.51.100.8");
        MockHttpServletResponse r3 = new MockHttpServletResponse();
        filter.doFilter(third, r3, new MockFilterChain());
        assertThat(r3.getStatus()).isEqualTo(200);
    }

    private MockHttpServletResponse pass(RateLimitFilter filter, String uri)
            throws ServletException, IOException {
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(uri), response, new MockFilterChain());
        return response;
    }

    private static Clock fixedClock() {
        return Clock.fixed(Instant.ofEpochSecond(1_700_000_000L), ZoneOffset.UTC);
    }
}
