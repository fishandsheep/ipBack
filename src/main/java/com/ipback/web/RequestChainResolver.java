package com.ipback.web;

import com.ipback.core.ChainResult;
import com.ipback.core.IpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.util.Collections;

/**
 * Servlet → 解析器的桥：把请求里的链路证据（RemoteAddr、全部 X-Forwarded-For、
 * X-Real-IP）收敛到一处，供控制器与限流过滤器共用。
 *
 * <p>核心解析逻辑保持在 {@link com.ipback.core} 中纯粹（只吃字符串，便于单测），
 * servlet 相关的头提取只出现在这一层。</p>
 */
@Component
public class RequestChainResolver {

    private final IpResolver resolver;

    public RequestChainResolver(IpResolver resolver) {
        this.resolver = resolver;
    }

    /** 解析当前请求的客户端 IP 与链路。 */
    public ChainResult resolve(HttpServletRequest request) {
        return resolver.resolve(request.getRemoteAddr(),
                joinedForwardedFor(request), request.getHeader("X-Real-IP"));
    }

    /** 多个 X-Forwarded-For 头按出现顺序合并（RFC 7230 语义：等价于逗号拼接）。 */
    static String joinedForwardedFor(HttpServletRequest request) {
        var headers = request.getHeaders("X-Forwarded-For");
        if (!headers.hasMoreElements()) {
            return null;
        }
        return String.join(",", Collections.list(headers));
    }
}
