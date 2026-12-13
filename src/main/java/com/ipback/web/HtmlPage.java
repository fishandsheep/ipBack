package com.ipback.web;

import com.ipback.core.ChainResult;
import com.ipback.core.Hop;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 服务端渲染首页（模板在 classpath:templates/home.html）。
 *
 * <p>不引入模板引擎：页面只有一个、结构稳定，占位符替换 + 严格 HTML 转义
 * 足以保持零额外依赖；所有插值都经过 {@link #escape}，包括来自请求头的值。</p>
 */
@Component
public final class HtmlPage {

    private static final Map<String, Map<String, String>> STRINGS = Map.of(
            "zh", Map.ofEntries(
                    Map.entry("title", "我的 IP 是什么？— ipback"),
                    Map.entry("description", "自托管 IP 查询：返回客户端真实 IP 与完整代理链路分析"),
                    Map.entry("h1", "你的 IP"),
                    Map.entry("copy", "复制"),
                    Map.entry("source_label", "判定依据"),
                    Map.entry("spoof", "⚠ X-Forwarded-For 含客户端注入的条目，已被忽略 —— 客户端伪造无效"),
                    Map.entry("chain_title", "请求链路（从服务向外）"),
                    Map.entry("trust_th", "可信"),
                    Map.entry("via_th", "来源"),
                    Map.entry("you", "← 你"),
                    Map.entry("trusted", "可信"),
                    Map.entry("untrusted", "不可信"),
                    Map.entry("raw_label", "原始请求头"),
                    Map.entry("served_by_label", "服务实例"),
                    Map.entry("trusted_label", "信任代理"),
                    Map.entry("tagline", "自托管 · 无追踪 · 无状态"),
                    Map.entry("lang_toggle_label", "English"),
                    Map.entry("lang_toggle_title", "切换语言")),
            "en", Map.ofEntries(
                    Map.entry("title", "What is my IP? — ipback"),
                    Map.entry("description", "Self-hosted IP lookup: your real client IP plus full proxy-chain forensics"),
                    Map.entry("h1", "Your IP"),
                    Map.entry("copy", "copy"),
                    Map.entry("source_label", "Determined via"),
                    Map.entry("spoof", "⚠ X-Forwarded-For contained client-injected entries — ignored, spoofing is ineffective"),
                    Map.entry("chain_title", "Request chain (inside → out)"),
                    Map.entry("trust_th", "Trusted"),
                    Map.entry("via_th", "Source"),
                    Map.entry("you", "← you"),
                    Map.entry("trusted", "trusted"),
                    Map.entry("untrusted", "untrusted"),
                    Map.entry("raw_label", "Raw request headers"),
                    Map.entry("served_by_label", "Served by"),
                    Map.entry("trusted_label", "Trusted proxies"),
                    Map.entry("tagline", "self-hosted · no tracking · stateless"),
                    Map.entry("lang_toggle_label", "中文"),
                    Map.entry("lang_toggle_title", "switch language")));

    private final String template;

    public HtmlPage() {
        try {
            template = StreamUtils.copyToString(
                    new ClassPathResource("templates/home.html").getInputStream(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("无法读取首页模板", e);
        }
    }

    /** @param lang "zh" 或 "en"（非法值按 zh 处理） */
    public String render(ChainResult chain, String servedBy, String trustedProxies,
                         Map<String, String> headers, String lang) {
        String l = STRINGS.containsKey(lang) ? lang : "zh";
        Map<String, String> s = STRINGS.get(l);
        String other = l.equals("zh") ? "en" : "zh";

        String hopRows = hopRows(chain, s);
        String headerRows = headers.entrySet().stream()
                .map(e -> "<dt>" + escape(e.getKey()) + "</dt><dd><code>" + escape(e.getValue()) + "</code></dd>")
                .collect(Collectors.joining("\n"));
        String notes = chain.notes().isEmpty() ? ""
                : "<ul class=\"notes\">" + chain.notes().stream()
                        .map(n -> "<li>" + escape(n) + "</li>")
                        .collect(Collectors.joining()) + "</ul>";

        String spoof = chain.clientSuppliedForwardedFor()
                ? "<p class=\"warning\">" + s.get("spoof") + "</p>" : "";

        return template
                .replace("{{LANG}}", l)
                .replace("{{TITLE}}", escape(s.get("title")))
                .replace("{{DESCRIPTION}}", escape(s.get("description")))
                .replace("{{LANG_TOGGLE_URL}}", "/?lang=" + other)
                .replace("{{LANG_TOGGLE_LABEL}}", s.get("lang_toggle_label"))
                .replace("{{LANG_TOGGLE_TITLE}}", escape(s.get("lang_toggle_title")))
                .replace("{{H1}}", s.get("h1"))
                .replace("{{IP}}", escape(chain.clientIp()))
                .replace("{{COPY_LABEL}}", s.get("copy"))
                .replace("{{SOURCE_LABEL}}", s.get("source_label"))
                .replace("{{SOURCE}}", escape(chain.describe()))
                .replace("{{SPOOF_BANNER}}", spoof)
                .replace("{{CHAIN_TITLE}}", s.get("chain_title"))
                .replace("{{TRUST_TH}}", s.get("trust_th"))
                .replace("{{VIA_TH}}", s.get("via_th"))
                .replace("{{HOP_ROWS}}", hopRows)
                .replace("{{NOTES_BLOCK}}", notes)
                .replace("{{RAW_LABEL}}", s.get("raw_label"))
                .replace("{{HEADER_ROWS}}", headerRows)
                .replace("{{SERVED_BY_LABEL}}", s.get("served_by_label"))
                .replace("{{SERVED_BY}}", escape(servedBy))
                .replace("{{TRUSTED_LABEL}}", s.get("trusted_label"))
                .replace("{{TRUSTED_PROXIES}}", escape(trustedProxies))
                .replace("{{LANG_TOGGLE_TARGET}}", other)
                .replace("{{LANG_TOGGLE_TARGET_LABEL}}", s.get("lang_toggle_label"))
                .replace("{{TAGLINE}}", s.get("tagline"));
    }

    /** 逐跳渲染链路表（编号从 1 起，1 = 离服务最近的一跳）。 */
    private String hopRows(ChainResult chain, Map<String, String> s) {
        List<Hop> hops = chain.hops();
        StringBuilder rows = new StringBuilder();
        for (int i = 0; i < hops.size(); i++) {
            rows.append(hopRow(i + 1, hops.get(i), chain.clientIp(), s));
            if (i < hops.size() - 1) {
                rows.append('\n');
            }
        }
        return rows.toString();
    }

    private String hopRow(int number, Hop hop, String clientIp, Map<String, String> s) {
        boolean isClient = hop.ip().equals(clientIp) && !hop.trusted();
        String badge = hop.trusted()
                ? "<span class=\"badge trusted\">" + s.get("trusted") + "</span>"
                : "<span class=\"badge untrusted\">" + s.get("untrusted") + "</span>";
        return "<tr" + (isClient ? " class=\"client\"" : "") + ">"
                + "<td class=\"num\">" + number + "</td>"
                + "<td><code>" + escape(hop.ip()) + "</code></td>"
                + "<td>" + badge + "</td>"
                + "<td>" + escape(hop.via()) + "</td>"
                + "<td>" + (isClient ? "<span class=\"you\">" + s.get("you") + "</span>" : "") + "</td>"
                + "</tr>";
    }

    /** HTML 文本转义（含引号与控制字符，模板中插值一律先过这里）。 */
    static String escape(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder out = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '&' -> out.append("&amp;");
                case '"' -> out.append("&quot;");
                case '\'' -> out.append("&#39;");
                case '\r', '\n' -> out.append(' ');
                default -> {
                    if (c < 0x20) {
                        out.append(' ');
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.toString();
    }
}
