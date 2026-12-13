package com.ipback.web;

import com.ipback.config.AppProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 可选 CORS 过滤器（默认关闭以防内网部署拓扑泄露）。
 *
 * <p>位于 {@link SecurityHeadersFilter}(100) 与 {@link RateLimitFilter}(200) 之间：
 * 即使请求触发 429，浏览器跨域客户端也能读取响应头与 JSON 错误体；
 * OPTIONS 预检直接返回 204，不消耗限流配额。永不开启 Allow-Credentials。</p>
 */
@Component
@Order(150)
public class CorsFilter extends OncePerRequestFilter {

    private static final String EXPOSE_HEADERS =
            "X-RateLimit-Limit, X-RateLimit-Remaining, X-RateLimit-Reset, Retry-After";

    private final boolean enabled;
    private final boolean allowAll;
    private final Set<String> allowedOrigins;

    public CorsFilter(AppProperties props) {
        String raw = props.corsAllowedOrigins();
        if (raw == null || raw.isBlank()) {
            this.enabled = false;
            this.allowAll = false;
            this.allowedOrigins = Set.of();
        } else {
            String trimmed = raw.trim();
            if ("*".equals(trimmed)) {
                this.enabled = true;
                this.allowAll = true;
                this.allowedOrigins = Set.of();
            } else {
                Set<String> origins = new LinkedHashSet<>();
                for (String part : trimmed.split(",")) {
                    String origin = part.trim();
                    if (!origin.isEmpty()) {
                        if ("*".equals(origin)) {
                            origins.clear();
                            break;
                        }
                        origins.add(origin);
                    }
                }
                if (origins.isEmpty() && trimmed.contains("*")) {
                    this.enabled = true;
                    this.allowAll = true;
                    this.allowedOrigins = Set.of();
                } else {
                    this.enabled = !origins.isEmpty();
                    this.allowAll = false;
                    this.allowedOrigins = Set.copyOf(origins);
                }
            }
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        if (!enabled) {
            chain.doFilter(request, response);
            return;
        }
        String origin = request.getHeader("Origin");
        if (origin == null || origin.isBlank()) {
            chain.doFilter(request, response);
            return;
        }

        if (allowAll) {
            response.setHeader("Access-Control-Allow-Origin", "*");
            response.setHeader("Access-Control-Expose-Headers", EXPOSE_HEADERS);
        } else if (allowedOrigins.contains(origin)) {
            response.setHeader("Access-Control-Allow-Origin", origin);
            response.addHeader("Vary", "Origin");
            response.setHeader("Access-Control-Expose-Headers", EXPOSE_HEADERS);
        } else {
            response.addHeader("Vary", "Origin");
            chain.doFilter(request, response);
            return;
        }

        if ("OPTIONS".equalsIgnoreCase(request.getMethod())
                && request.getHeader("Access-Control-Request-Method") != null) {
            response.setHeader("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS");
            response.setHeader("Access-Control-Allow-Headers", "Accept, Accept-Language");
            response.setHeader("Access-Control-Max-Age", "86400");
            response.setStatus(HttpServletResponse.SC_NO_CONTENT);
            return;
        }

        chain.doFilter(request, response);
    }
}
