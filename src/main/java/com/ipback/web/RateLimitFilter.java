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
import java.util.Set;

/**
 * 限流过滤器：按解析出的客户端 IP 计数，超额直接 429（不进控制器）。
 * 静态资源与 /error 不计入，避免页面自身把额度吃光。
 */
@Component
@Order(200)
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Set<String> SKIP_PREFIXES = Set.of("/assets/", "/error");
    private static final Set<String> SKIP_PATHS = Set.of("/favicon.svg");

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

        if (!decision.allowed()) {
            long retryAfter = limiter.retryAfterSeconds();
            response.setHeader("Retry-After", String.valueOf(retryAfter));
            response.setStatus(429);
            response.setContentType("text/plain; charset=utf-8");
            response.getOutputStream().write(
                    ("429 too many requests: limit " + limiter.limit() + "/minute, retry in "
                            + retryAfter + "s\n").getBytes(StandardCharsets.UTF_8));
            return;
        }
        chain.doFilter(request, response);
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
