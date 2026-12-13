package com.ipback.web;

import com.ipback.config.AppProperties;
import com.ipback.core.ChainResult;
import com.ipback.core.TrustedProxies;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 三个对外端点：
 * <ul>
 *   <li>{@code GET /} —— 内容协商：浏览器得到页面，curl 得到纯文本，JSON 客户端得到 JSON；</li>
 *   <li>{@code GET /ip} —— 纯文本，一行一个 IP（脚本友好，icanhazip 风格）；</li>
 *   <li>{@code GET /api/ip} —— JSON 完整报告（IP + 链路 + 判定依据 + 原始头）。</li>
 * </ul>
 */
@RestController
public class IpController {

    /** 回显的代理相关头（教学对比用，真实判定只走 IpResolver）。 */
    private static final String[] ECHO_HEADERS = {
            "X-Forwarded-For", "X-Real-IP", "X-Forwarded-Proto", "Forwarded",
            "Proxy-Client-IP", "WL-Proxy-Client-IP"
    };

    private final AppProperties props;
    private final TrustedProxies trusted;
    private final HtmlPage page;
    private final RequestChainResolver requestChainResolver;

    public IpController(AppProperties props, TrustedProxies trusted, HtmlPage page,
                        RequestChainResolver requestChainResolver) {
        this.props = props;
        this.trusted = trusted;
        this.page = page;
        this.requestChainResolver = requestChainResolver;
    }

    @GetMapping("/")
    public ResponseEntity<Object> root(HttpServletRequest request,
                                       @RequestParam(name = "lang", required = false) String lang) {
        ChainResult chain = chain(request);
        String accept = headerOrEmpty(request, "Accept");

        if (accept.contains("text/html")) {
            return htmlResponse(chain, request, lang);
        }
        if (accept.contains("application/json")) {
            return ResponseEntity.ok()
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(report(chain, request));
        }
        return textResponse(chain.clientIp());
    }

    @GetMapping(value = "/ip", produces = "text/plain;charset=UTF-8")
    public String ip(HttpServletRequest request) {
        return chain(request).clientIp() + "\n";
    }

    @GetMapping(value = "/api/ip", produces = "application/json")
    public IpReport apiIp(HttpServletRequest request) {
        return report(chain(request), request);
    }

    // ---- 内部 ----

    private ChainResult chain(HttpServletRequest request) {
        return requestChainResolver.resolve(request);
    }

    private ResponseEntity<Object> htmlResponse(ChainResult chain, HttpServletRequest request, String lang) {
        String effectiveLang = lang != null ? lang : fromAcceptLanguage(request);
        String html = page.render(chain, props.name(), trusted.describe(), echoHeaders(request), effectiveLang);
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                .body(html);
    }

    private ResponseEntity<Object> textResponse(String ip) {
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8))
                .body(ip + "\n");
    }

    private IpReport report(ChainResult chain, HttpServletRequest request) {
        return new IpReport(
                chain.clientIp(),
                chain.describe(),
                props.name(),
                request.getRemoteAddr(),
                chain.clientSuppliedForwardedFor(),
                chain.hops(),
                chain.notes(),
                trusted.describe(),
                echoHeaders(request));
    }

    private Map<String, String> echoHeaders(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : ECHO_HEADERS) {
            if ("X-Forwarded-For".equals(name)) {
                headers.put(name, orEmpty(RequestChainResolver.joinedForwardedFor(request)));
            } else {
                headers.put(name, orEmpty(request.getHeader(name)));
            }
        }
        return headers;
    }

    private static String fromAcceptLanguage(HttpServletRequest request) {
        String acceptLanguage = headerOrEmpty(request, "Accept-Language");
        return acceptLanguage.startsWith("zh") ? "zh" : "en";
    }

    private static String headerOrEmpty(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value != null ? value : "";
    }

    private static String orEmpty(String value) {
        return value != null ? value : "";
    }
}
