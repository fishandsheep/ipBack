package com.ipback.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * 给所有响应加安全头；动态响应一律不缓存。
 *
 * <p>CSP 只放行本站静态资源（style/script 均为 'self'，模板不内联脚本与样式），
 * 页面因此不存在 XSS 放大面；frame-ancestors/nosniff/Permissions-Policy 关掉嵌入、
 * MIME 嗅探与无用浏览器权限。</p>
 */
@Component
@Order(100)
public class SecurityHeadersFilter extends OncePerRequestFilter {

    private static final String CSP = "default-src 'none'; style-src 'self'; script-src 'self'; "
            + "img-src 'self'; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'; form-action 'none'";

    private static final String PERMISSIONS_POLICY =
            "camera=(), microphone=(), geolocation=(), payment=(), usb=()";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("Permissions-Policy", PERMISSIONS_POLICY);
        response.setHeader("Content-Security-Policy", CSP);

        if (!isStaticAsset(request.getRequestURI())) {
            // IP 因请求而异，动态响应禁止任何缓存
            response.setHeader("Cache-Control", "no-store");
        }
        chain.doFilter(request, response);
    }

    static boolean isStaticAsset(String uri) {
        return uri.startsWith("/assets/") || uri.equals("/favicon.svg");
    }
}
