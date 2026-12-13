package com.ipback.web;

import com.ipback.ratelimit.RateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;

/**
 * 限流过滤器：按解析出的客户端 IP 计数，超额直接 429（不进控制器）。
 * 健康检查（/healthz）、静态资源与 /error 豁免，避免探活或页面自身耗尽额度。
 */
@Component
@Order(200)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> SKIP_PREFIXES = Set.of("/assets/", "/error");
    private static final Set<String> SKIP_PATHS = Set.of("/favicon.svg", "/healthz");

    private final RateLimiter limiter;
    private final RequestChainResolver requestChainResolver;

    public RateLimitFilter(RateLimiter limiter, RequestChainResolver requestChainResolver) {
        this.limiter = limiter;
        this.requestChainResolver = requestChainResolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        String uri = request.getRequestURI();
        if (!limiter.enabled() || isSkipped(uri)) {
            chain.doFilter(request, response);
            return;
        }

        String clientIp = requestChainResolver.resolve(request).clientIp();
        RateLimiter.Decision decision = limiter.tryAcquire(clientIp);
        response.setHeader("X-RateLimit-Limit", String.valueOf(limiter.limit()));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(Math.max(0, decision.remaining())));
        response.setHeader("X-RateLimit-Reset", String.valueOf(decision.resetEpochSeconds()));

        if (!decision.allowed()) {
            long retryAfter = decision.retryAfterSeconds();
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setStatus(429);
            if (wantsJson(uri, request)) {
                response.setContentType("application/json; charset=utf-8");
                String json = "{\"status\":429,\"error\":\"too many requests\",\"limit\":"
                        + limiter.limit() + ",\"retryAfter\":" + retryAfter + "}";
                response.getOutputStream().write(json.getBytes(StandardCharsets.UTF_8));
            } else {
                response.setContentType("text/plain; charset=utf-8");
                String body = "429 too many requests: limit " + limiter.limit()
                        + "/minute, retry in " + retryAfter + "s\n";
                response.getOutputStream().write(body.getBytes(StandardCharsets.UTF_8));
            }
            return;
        }
        chain.doFilter(request, response);
    }

    private static boolean wantsJson(String uri, HttpServletRequest request) {
        if (uri.startsWith("/api/")) {
            return true;
        }
        String format = request.getParameter("format");
        if (format != null && "json".equalsIgnoreCase(format.trim())) {
            return true;
        }
        String accept = request.getHeader("Accept");
        if (accept == null || accept.isBlank()) {
            return false;
        }
        String lower = accept.toLowerCase(Locale.ROOT);
        return lower.contains("application/json") && !lower.contains("text/html");
    }

    private static boolean isSkipped(String uri) {
        if (SKIP_PATHS.contains(uri)) {
            return true;
        }
        for (String prefix : SKIP_PREFIXES) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }
}
