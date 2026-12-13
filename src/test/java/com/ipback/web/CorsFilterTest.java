package com.ipback.web;

import com.ipback.config.AppProperties;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;

import static org.assertj.core.api.Assertions.assertThat;

class CorsFilterTest {

    private static AppProperties props(String cors) {
        return new AppProperties("test", "none", "auto", 120, cors);
    }

    @Test
    void disabledByDefaultEmitsNoCorsHeaders() throws ServletException, IOException {
        CorsFilter filter = new CorsFilter(props(""));
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/ip");
        req.addHeader("Origin", "https://evil.example");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());

        assertThat(res.getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(res.getHeader("Access-Control-Allow-Credentials")).isNull();
    }

    @Test
    void wildcardModeAllowsAnyOriginAndHandlesPreflight() throws ServletException, IOException {
        CorsFilter filter = new CorsFilter(props("*"));

        MockHttpServletRequest preflight = new MockHttpServletRequest("OPTIONS", "/api/ip");
        preflight.addHeader("Origin", "https://app.example.com");
        preflight.addHeader("Access-Control-Request-Method", "GET");
        MockHttpServletResponse preRes = new MockHttpServletResponse();
        MockFilterChain preChain = new MockFilterChain();
        filter.doFilter(preflight, preRes, preChain);

        assertThat(preRes.getStatus()).isEqualTo(204);
        assertThat(preRes.getHeader("Access-Control-Allow-Origin")).isEqualTo("*");
        assertThat(preRes.getHeader("Access-Control-Allow-Methods")).contains("GET");
        assertThat(preRes.getHeader("Access-Control-Allow-Credentials")).isNull();
        assertThat(preChain.getRequest()).isNull(); // preflight short-circuits before controller/rate-limiter

        MockHttpServletRequest get = new MockHttpServletRequest("GET", "/api/ip");
        get.addHeader("Origin", "https://app.example.com");
        MockHttpServletResponse getRes = new MockHttpServletResponse();
        filter.doFilter(get, getRes, new MockFilterChain());
        assertThat(getRes.getHeader("Access-Control-Allow-Origin")).isEqualTo("*");
        assertThat(getRes.getHeader("Access-Control-Expose-Headers")).contains("Retry-After");
    }

    @Test
    void explicitOriginAllowlistMatchesOnlyConfiguredOrigins() throws ServletException, IOException {
        CorsFilter filter = new CorsFilter(props("https://good.example, https://also-good.example"));

        MockHttpServletRequest ok = new MockHttpServletRequest("GET", "/api/ip");
        ok.addHeader("Origin", "https://good.example");
        MockHttpServletResponse okRes = new MockHttpServletResponse();
        filter.doFilter(ok, okRes, new MockFilterChain());
        assertThat(okRes.getHeader("Access-Control-Allow-Origin")).isEqualTo("https://good.example");
        assertThat(okRes.getHeader("Vary")).contains("Origin");

        MockHttpServletRequest denied = new MockHttpServletRequest("GET", "/api/ip");
        denied.addHeader("Origin", "https://evil.example");
        MockHttpServletResponse deniedRes = new MockHttpServletResponse();
        filter.doFilter(denied, deniedRes, new MockFilterChain());
        assertThat(deniedRes.getHeader("Access-Control-Allow-Origin")).isNull();
        assertThat(deniedRes.getHeader("Vary")).contains("Origin");
    }
}
