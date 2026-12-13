package com.ipback.web;

import com.ipback.config.AppProperties;
import com.ipback.core.ChainResult;
import com.ipback.core.TrustedProxies;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 四个对外端点：
 * <ul>
 *   <li>{@code GET /} —— RFC 9110 内容协商（浏览器→HTML、JSON 客户端→JSON、curl→纯文本；支持 {@code ?format=text|json|html}）；</li>
 *   <li>{@code GET /ip} —— 纯文本，一行一个 IP（脚本友好，icanhazip 风格）；</li>
 *   <li>{@code GET /api/ip} —— JSON 完整取证报告（IP + 版本/网段分类 + 协议 + 链路 + 伪造条目 + 原始头）；</li>
 *   <li>{@code GET /healthz} —— 轻量健康探活端点（豁免限流，避免探活与业务争抢配额）。</li>
 * </ul>
 */
@RestController
public class IpController {

    /** 始终回显的核心代理头（教学对比与 API 向后兼容）。 */
    private static final String[] CORE_ECHO_HEADERS = {
            "X-Forwarded-For", "X-Real-IP", "X-Forwarded-Proto", "Forwarded",
            "Proxy-Client-IP", "WL-Proxy-Client-IP"
    };

    /** 仅在请求携带时附加回显的现代云/CDN 代理头，避免噪音。 */
    private static final String[] OPTIONAL_ECHO_HEADERS = {
            "X-Forwarded-Host", "X-Forwarded-Port", "CF-Connecting-IP", "True-Client-IP", "Fly-Client-IP"
    };

    /** 单条回显头最大长度（防止超大恶意头放大响应体积）。 */
    private static final int MAX_ECHO_LEN = 2048;

    private static final MediaType TEXT_PLAIN_UTF8 = new MediaType(MediaType.TEXT_PLAIN, StandardCharsets.UTF_8);
    private static final MediaType TEXT_HTML_UTF8 = new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8);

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
                                       @RequestParam(name = "lang", required = false) String lang,
                                       @RequestParam(name = "format", required = false) String format) {
        ChainResult chain = chain(request);
        Format chosen = negotiateFormat(format, request.getHeader("Accept"));

        return switch (chosen) {
            case HTML -> htmlResponse(chain, request, lang);
            case JSON -> ResponseEntity.ok()
                    .header("Vary", "Accept")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(report(chain, request));
            case TEXT -> ResponseEntity.ok()
                    .header("Vary", "Accept")
                    .contentType(TEXT_PLAIN_UTF8)
                    .body(chain.clientIp() + "\n");
        };
    }

    @GetMapping(value = "/ip", produces = "text/plain;charset=UTF-8")
    public String ip(HttpServletRequest request) {
        return chain(request).clientIp() + "\n";
    }

    @GetMapping(value = "/api/ip", produces = "application/json")
    public IpReport apiIp(HttpServletRequest request) {
        return report(chain(request), request);
    }

    @GetMapping("/healthz")
    public ResponseEntity<Object> healthz(HttpServletRequest request) {
        String accept = headerOrEmpty(request, "Accept").toLowerCase(Locale.ROOT);
        if (accept.contains("text/plain") && !accept.contains("application/json")) {
            return ResponseEntity.ok()
                    .contentType(TEXT_PLAIN_UTF8)
                    .body("ok\n");
        }
        return ResponseEntity.ok()
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("status", "ok", "servedBy", props.name()));
    }

    // ---- 内部 ----

    enum Format { TEXT, JSON, HTML }

    /**
     * 按 RFC 9110 协商响应格式：支持显式 {@code ?format=text|json|html} 覆盖，
     * 否则解析 {@code Accept} 的媒体类型与 q 权重（尊重 q=0 拒绝，{@code * / *} 默认纯文本）。
     */
    static Format negotiateFormat(String explicitFormat, String acceptHeader) {
        if (explicitFormat != null && !explicitFormat.isBlank()) {
            switch (explicitFormat.trim().toLowerCase(Locale.ROOT)) {
                case "html" -> { return Format.HTML; }
                case "json" -> { return Format.JSON; }
                case "text", "txt", "plain" -> { return Format.TEXT; }
                default -> { /* 忽略未知 format，回退到 Accept 协商 */ }
            }
        }
        if (acceptHeader == null || acceptHeader.isBlank()) {
            return Format.TEXT;
        }
        List<MediaType> accepted;
        try {
            accepted = MediaType.parseMediaTypes(acceptHeader);
        } catch (InvalidMediaTypeException e) {
            return Format.TEXT;
        }
        double qHtml = bestQuality(accepted, MediaType.TEXT_HTML);
        double qJson = bestQuality(accepted, MediaType.APPLICATION_JSON);
        double qText = bestQuality(accepted, MediaType.TEXT_PLAIN);

        // 只考虑显式匹配（非通配符）的最高权重；全通配符（curl 的 */*）默认走纯文本
        double explicitHtml = explicitQuality(accepted, MediaType.TEXT_HTML);
        double explicitJson = explicitQuality(accepted, MediaType.APPLICATION_JSON);
        double explicitText = explicitQuality(accepted, MediaType.TEXT_PLAIN);

        if (explicitHtml < 0 && explicitJson < 0 && explicitText < 0) {
            return Format.TEXT;
        }
        double effHtml = qHtml;
        double effJson = qJson;
        double effText = qText;

        // 仅在显式声明了对应类型（q > 0）时与其竞争；若同时有更高 q 的另一类型则胜出
        if (explicitHtml > 0 && effHtml >= effJson && effHtml >= effText) {
            return Format.HTML;
        }
        if (explicitJson > 0 && effJson >= effHtml && effJson >= effText) {
            return Format.JSON;
        }
        if (explicitText > 0 && effText >= effHtml && effText >= effJson) {
            return Format.TEXT;
        }
        // 兜底：若某个显式类型 q=0 而另一个通配可接受，选剩余最高
        if (effText > 0) return Format.TEXT;
        if (effJson > 0) return Format.JSON;
        if (effHtml > 0) return Format.HTML;
        return Format.TEXT;
    }

    /** 精确匹配某具体媒体类型的 q 值（不含通配符），未显式声明返回 -1。 */
    private static double explicitQuality(List<MediaType> accepted, MediaType target) {
        double best = -1.0;
        for (MediaType mt : accepted) {
            if (!mt.isWildcardType() && !mt.isWildcardSubtype()
                    && mt.getType().equalsIgnoreCase(target.getType())
                    && mt.getSubtype().equalsIgnoreCase(target.getSubtype())) {
                best = Math.max(best, mt.getQualityValue());
            }
        }
        return best;
    }

    /** 某具体媒体类型的有效 q 值（精确优先于 type/* 优先于 * / *）。 */
    private static double bestQuality(List<MediaType> accepted, MediaType target) {
        double exact = explicitQuality(accepted, target);
        if (exact >= 0) {
            return exact;
        }
        double typeWildcard = -1.0;
        double anyWildcard = -1.0;
        for (MediaType mt : accepted) {
            if (mt.isWildcardType()) {
                anyWildcard = Math.max(anyWildcard, mt.getQualityValue());
            } else if (mt.isWildcardSubtype() && mt.getType().equalsIgnoreCase(target.getType())) {
                typeWildcard = Math.max(typeWildcard, mt.getQualityValue());
            }
        }
        if (typeWildcard >= 0) return typeWildcard;
        return Math.max(0.0, anyWildcard);
    }

    /** 按 RFC 4647 解析 Accept-Language（支持大小写与 q 权重，畸形头静默回落 en）。 */
    static String negotiateLang(String explicitLang, String acceptLanguageHeader) {
        if (explicitLang != null && !explicitLang.isBlank()) {
            return explicitLang.trim().toLowerCase(Locale.ROOT);
        }
        if (acceptLanguageHeader == null || acceptLanguageHeader.isBlank()) {
            return "en";
        }
        try {
            List<Locale.LanguageRange> ranges = Locale.LanguageRange.parse(acceptLanguageHeader);
            for (Locale.LanguageRange range : ranges) {
                if (range.getWeight() <= 0.0) {
                    continue;
                }
                String tag = range.getRange();
                if (tag.equals("zh") || tag.startsWith("zh-")) {
                    return "zh";
                }
                if (tag.equals("en") || tag.startsWith("en-")) {
                    return "en";
                }
            }
        } catch (IllegalArgumentException ignored) {
            // 畸形 Accept-Language 头按默认英文处理
        }
        return "en";
    }

    private ChainResult chain(HttpServletRequest request) {
        return requestChainResolver.resolve(request);
    }

    private ResponseEntity<Object> htmlResponse(ChainResult chain, HttpServletRequest request, String lang) {
        String effectiveLang = negotiateLang(lang, request.getHeader("Accept-Language"));
        String html = page.render(chain, props.name(), trusted.describe(), echoHeaders(request), effectiveLang);
        return ResponseEntity.ok()
                .header("Vary", "Accept, Accept-Language")
                .contentType(TEXT_HTML_UTF8)
                .body(html);
    }

    private IpReport report(ChainResult chain, HttpServletRequest request) {
        return new IpReport(
                chain.clientIp(),
                chain.ipVersion(),
                chain.ipScope(),
                chain.scheme(),
                chain.kind(),
                chain.describe(),
                props.name(),
                request.getRemoteAddr(),
                chain.clientSuppliedForwardedFor(),
                chain.ignoredEntries(),
                chain.hops(),
                chain.notes(),
                trusted.describe(),
                echoHeaders(request));
    }

    private Map<String, String> echoHeaders(HttpServletRequest request) {
        Map<String, String> headers = new LinkedHashMap<>();
        for (String name : CORE_ECHO_HEADERS) {
            headers.put(name, boundEcho(joinedOrSingle(request, name)));
        }
        for (String name : OPTIONAL_ECHO_HEADERS) {
            String value = joinedOrSingle(request, name);
            if (!value.isEmpty()) {
                headers.put(name, boundEcho(value));
            }
        }
        return headers;
    }

    private static String joinedOrSingle(HttpServletRequest request, String name) {
        if ("X-Forwarded-For".equals(name) || "Forwarded".equals(name) || "X-Forwarded-Proto".equals(name)) {
            return orEmpty(RequestChainResolver.joinedHeader(request, name, ", "));
        }
        return orEmpty(request.getHeader(name));
    }

    private static String boundEcho(String value) {
        if (value.length() <= MAX_ECHO_LEN) {
            return value;
        }
        return value.substring(0, MAX_ECHO_LEN) + "...";
    }

    private static String headerOrEmpty(HttpServletRequest request, String name) {
        String value = request.getHeader(name);
        return value != null ? value : "";
    }

    private static String orEmpty(String value) {
        return value != null ? value : "";
    }
}
