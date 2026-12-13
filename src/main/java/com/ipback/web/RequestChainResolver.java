package com.ipback.web;

import com.ipback.core.ChainResult;
import com.ipback.core.IpResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import java.util.Collections;

/**
 * Servlet → 解析器的桥：把请求里的链路证据（RemoteAddr、X-Forwarded-For、Forwarded、
 * X-Real-IP、X-Forwarded-Proto、scheme）收敛到一处，供控制器与限流过滤器共用。
 *
 * <p>同一请求内将解析结果缓存在 request attribute 中，避免限流过滤器与控制器重复解析。</p>
 */
@Component
public class RequestChainResolver {

    static final String ATTR_CHAIN_RESULT = RequestChainResolver.class.getName() + ".CHAIN_RESULT";

    private final IpResolver resolver;

    public RequestChainResolver(IpResolver resolver) {
        this.resolver = resolver;
    }

    /** 解析当前请求的客户端 IP 与链路（同一请求内幂等缓存）。 */
    public ChainResult resolve(HttpServletRequest request) {
        Object cached = request.getAttribute(ATTR_CHAIN_RESULT);
        if (cached instanceof ChainResult result) {
            return result;
        }
        IpResolver.RequestEvidence evidence = new IpResolver.RequestEvidence(
                request.getRemoteAddr(),
                joinedHeader(request, "X-Forwarded-For", ","),
                joinedHeader(request, "Forwarded", ","),
                request.getHeader("X-Real-IP"),
                joinedHeader(request, "X-Forwarded-Proto", ","),
                request.getScheme());
        ChainResult result = resolver.resolve(evidence);
        request.setAttribute(ATTR_CHAIN_RESULT, result);
        return result;
    }

    /** 多个同名头按出现顺序合并（RFC 9110 §5.3 语义：等价于逗号拼接）。 */
    static String joinedHeader(HttpServletRequest request, String name, String delimiter) {
        var headers = request.getHeaders(name);
        if (headers == null || !headers.hasMoreElements()) {
            return null;
        }
        return String.join(delimiter, Collections.list(headers));
    }
}
